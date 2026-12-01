package com.example.billing.payment;

import java.time.Clock;
import java.util.Optional;

import com.example.billing.audit.AuditRecorder;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceNotFoundException;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.money.Yen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 決済サービスの入金の通知を受けて、入金を記録し、請求に当てる。同じ通知が何度届いても入金は1件にする。
 * 請求が無い通知は入金にせず確認待ちにし、担当者が認める（請求を選んで入金にする）か退ける。
 * <p>
 * トランザクションは {@link TransactionTemplate} で張る。一意制約で止まったトランザクションは戻すしかないので、
 * 「同じ通知だったか」を確かめるのはそのトランザクションの外で行う。{@code @Transactional} だと、
 * 外側を別の Bean に分ける必要がある（同じクラスの中から呼ぶとプロキシを通らない）。
 * 同じ理由で、どのメソッドも呼ぶ側のトランザクションの外から呼ぶ（中から呼ぶと例外にする）。
 */
@Service
public class PaymentNotificationService {

	static final String ACTION_RECEIVE = "RECEIVE_PAYMENT_NOTIFICATION";

	static final String ACTION_ACCEPT = "ACCEPT_PAYMENT_NOTIFICATION";

	static final String ACTION_REJECT = "REJECT_PAYMENT_NOTIFICATION";

	private static final Logger log = LoggerFactory.getLogger(PaymentNotificationService.class);

	private final PaymentNotificationRepository notifications;

	private final InvoiceRepository invoices;

	private final PaymentRepository payments;

	private final AllocationRepository allocations;

	private final AuditRecorder audit;

	private final ApplicationEventPublisher events;

	private final TransactionTemplate tx;

	/** 読むだけのトランザクション（確認待ちの一覧）。設定は {@link #tx} を写して、読むだけにしたもの。 */
	private final TransactionTemplate readOnlyTx;

	private final Clock clock;

	public PaymentNotificationService(PaymentNotificationRepository notifications, InvoiceRepository invoices,
			PaymentRepository payments, AllocationRepository allocations, AuditRecorder audit,
			ApplicationEventPublisher events, TransactionTemplate tx, Clock clock) {
		this.notifications = notifications;
		this.invoices = invoices;
		this.payments = payments;
		this.allocations = allocations;
		this.audit = audit;
		this.events = events;
		this.tx = tx;
		this.readOnlyTx = new TransactionTemplate(tx.getTransactionManager(), tx);
		this.readOnlyTx.setReadOnly(true);
		this.clock = clock;
	}

	/** 決済サービスの通知を受ける。 */
	public Receipt receive(String provider, String notificationId, long invoiceId, Yen amount) {
		requireNoTransaction();
		try {
			return tx.execute(status -> record(provider, notificationId, invoiceId, amount));
		}
		catch (DataIntegrityViolationException e) {
			// 同じ通知が先に確定していた。同時に届いたときは、先の取引の確定を待ってから一意制約で止まる
			return tx.execute(status -> alreadyReceived(provider, notificationId, invoiceId, amount, e));
		}
	}

	/** 確認待ちの通知を、担当者が選んだ請求で入金にする。同じ請求で2回認めても入金は1件。 */
	public Receipt accept(long id, long invoiceId) {
		requireNoTransaction();
		return tx.execute(status -> {
			PaymentNotification notification = lockNotification(id);
			if (notification.getStatus() == NotificationStatus.PROCESSED
					&& Long.valueOf(invoiceId).equals(notification.getAppliedInvoiceId())) {
				return duplicateReceipt(notification);
			}
			// 状態を先に見る。確認待ちでない通知は、請求があるかを見る前に（請求のロックも取らずに）止める
			notification.requirePending();
			Invoice invoice = invoices.findByIdForUpdate(invoiceId)
				.orElseThrow(() -> new InvoiceNotFoundException(invoiceId));
			Payment payment = applyTo(notification, invoice);
			audit.recordSuccess(ACTION_ACCEPT, invoiceId, payment.getId(), notification.getAmount());
			return Receipt.processed(notification, payment, false);
		});
	}

	/** 確認待ちの通知を、本物の入金ではないとして退ける。お金は動かない。2回退けても同じ結果。 */
	public Receipt reject(long id) {
		requireNoTransaction();
		return tx.execute(status -> {
			PaymentNotification notification = lockNotification(id);
			if (notification.getStatus() == NotificationStatus.REJECTED) {
				return Receipt.unprocessed(notification, true);
			}
			notification.reject();
			audit.recordDecision(ACTION_REJECT, notification.getInvoiceId(), notification.getAmount(),
					"通知 " + notification.getProvider() + "/" + notification.getNotificationId() + " を退けた");
			return Receipt.unprocessed(notification, false);
		});
	}

	/**
	 * 確認待ちの通知を、受けた順（ID の順）に1ページ。1ページ分と全件数を、1 つの読むだけのトランザクションで読む
	 * （請求の検索と同じく、1 つの要求の SQL を 1 つの読むだけのトランザクションで読む）。
	 */
	public Page<PaymentNotification> pending(int page, int size) {
		return readOnlyTx.execute(
				status -> notifications.findByStatusOrderById(NotificationStatus.PENDING, PageRequest.of(page, size)));
	}

	private Receipt record(String provider, String notificationId, long invoiceId, Yen amount) {
		// 通知を先に記録する。同じ通知なら、請求のロックを待つ前に、ここで一意制約で止まる
		PaymentNotification notification = notifications
			.save(new PaymentNotification(provider, notificationId, invoiceId, amount, clock.instant()));
		Optional<Invoice> invoice = invoices.findByIdForUpdate(invoiceId);
		if (invoice.isEmpty()) {
			// 届いたお金の記録は残すが、確かめるまで入金には数えない。主な守りは支払いを作る側で、これはセーフティーネット
			log.warn("請求が無い通知を確認待ちにしました: provider={} notificationId={} invoiceId={} amount={}", provider,
					notificationId, invoiceId, amount);
			return Receipt.unprocessed(notification, false);
		}
		Payment payment = applyTo(notification, invoice.get());
		events.publishEvent(new PaymentReceived(payment.getId(), invoiceId, amount, payment.getAllocatedAmount()));
		audit.recordSuccess(ACTION_RECEIVE, invoiceId, payment.getId(), amount);
		return Receipt.processed(notification, payment, false);
	}

	/**
	 * 通知から入金を作り、請求残高まで当てる。届いたお金は拒否できないので、超えた分は当てずに入金に残す。
	 * 通知の状態は {@code process} が確かめる（受けるときは作ったばかりの確認待ち、認めるときは先に {@code requirePending} で確かめているので、ここは二重の備え）。
	 */
	private Payment applyTo(PaymentNotification notification, Invoice invoice) {
		notification.process(invoice.getId());
		Payment payment = payments.save(Payment.fromNotification(notification, clock.instant()));
		Yen allocated = payment.getAmount().min(invoice.getBalance());
		if (allocated.isPositive()) {
			allocations.save(Allocation.apply(payment, invoice, allocated));
		}
		if (payment.getUnallocatedAmount().isPositive()) {
			log.warn("まだ当てていない額があります: paymentId={} invoiceId={} unallocated={}", payment.getId(),
					invoice.getId(), payment.getUnallocatedAmount());
		}
		return payment;
	}

	private Receipt alreadyReceived(String provider, String notificationId, long invoiceId, Yen amount,
			DataIntegrityViolationException cause) {
		PaymentNotification notification = notifications.findByProviderAndNotificationId(provider, notificationId)
			.orElseThrow(() -> cause);
		if (!notification.hasSameContent(invoiceId, amount)) {
			throw new NotificationConflictException(provider, notificationId, invoiceId, amount);
		}
		if (notification.getStatus() == NotificationStatus.PROCESSED) {
			return duplicateReceipt(notification);
		}
		return Receipt.unprocessed(notification, true);
	}

	private PaymentNotification lockNotification(long id) {
		return notifications.findByIdForUpdate(id).orElseThrow(() -> new NotificationNotFoundException(id));
	}

	/** 前に入金にした通知の結果。入金は読み直す（前の取引が確定した後の値を返す）。 */
	private Receipt duplicateReceipt(PaymentNotification notification) {
		Payment payment = payments.findByNotification(notification).orElseThrow();
		return Receipt.processed(notification, payment, true);
	}

	/** 呼ぶ側のトランザクションに入ると、一意制約の失敗で外側ごと戻すしかなくなり、重複を確かめられない。 */
	private static void requireNoTransaction() {
		// 同じ形の確かめが PaymentAllocationService#receive にもある（2 か所。外から呼ばせたい理由は別）。
		// 同じものが 3 回以上出てきたらまとめる、と決めているので、今は共通の部品にしていない。
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("決済の通知の処理は、トランザクションの外から呼んでください");
		}
	}

	/**
	 * 受け付けた結果。{@code id} はこのシステムでの通知の ID。{@code invoiceId} は、入金にした通知なら当てる先にした請求、
	 * それ以外は通知に書かれていた請求。{@code duplicate} は、同じ通知（または同じ操作）を前に受け付けていたこと。
	 * {@code paymentId}・{@code allocatedAmount}・{@code unallocatedAmount} は、入金にした通知だけが持ち、
	 * {@code amount = allocatedAmount + unallocatedAmount} が成り立つ（作るときに確かめる）。入金にしていない通知（確認待ち・退けた）では
	 * 3 つとも null（0 だと「当てた額 0 円」に見え、入金が無いことと区別できない。本人決定 2026-11-05）。
	 */
	public record Receipt(long id, NotificationStatus status, Long paymentId, long invoiceId, Yen amount,
			Yen allocatedAmount, Yen unallocatedAmount, boolean duplicate) {

		public Receipt {
			boolean processed = status == NotificationStatus.PROCESSED;
			if ((paymentId != null) != processed || (allocatedAmount != null) != processed
					|| (unallocatedAmount != null) != processed) {
				throw new IllegalArgumentException("入金の ID・当てた額・まだ当てていない額は、入金にした通知だけが持ちます: status="
						+ status + " paymentId=" + paymentId + " allocatedAmount=" + allocatedAmount
						+ " unallocatedAmount=" + unallocatedAmount);
			}
			if (processed && !amount.equals(allocatedAmount.plus(unallocatedAmount))) {
				throw new IllegalArgumentException("届いた額は、当てた額とまだ当てていない額の合計にします: amount=" + amount
						+ " allocatedAmount=" + allocatedAmount + " unallocatedAmount=" + unallocatedAmount);
			}
		}

		/** 入金にした通知の結果。 */
		static Receipt processed(PaymentNotification notification, Payment payment, boolean duplicate) {
			return new Receipt(notification.getId(), notification.getStatus(), payment.getId(),
					notification.getAppliedInvoiceId(), payment.getAmount(),
					payment.getAllocatedAmount(), payment.getUnallocatedAmount(), duplicate);
		}

		/** 入金にしていない通知（確認待ち・退けた）の結果。入金が無いので、入金の ID と金額の内訳は null。 */
		static Receipt unprocessed(PaymentNotification notification, boolean duplicate) {
			return new Receipt(notification.getId(), notification.getStatus(), null, notification.getInvoiceId(),
					notification.getAmount(), null, null, duplicate);
		}

	}

}
