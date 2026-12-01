package com.example.billing.payment;

import java.time.Clock;
import java.time.LocalDate;

import com.example.billing.audit.AuditRecorder;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceNotFoundException;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.money.Yen;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 手入力の入金を記録して、請求に当てる。
 * <p>
 * 払いすぎの失敗の監査は、本体のトランザクションを戻した後（外）で書く。中で書くと、本体の DB の接続と請求の行のロックを
 * 持ったまま、監査のためにもう 1 本の接続を待つ。同じ請求に接続の上限と同じ数の入金が同時に来ると、空く接続が無く、
 * 接続の待ちの時間切れ（既定 30 秒）まで止まり、失敗の監査も消えた（テーマ4。docs/なぜ/テーマ4_障害の調査.md）。
 * 外と中を 1 つのクラスに並べるため、トランザクションは {@code @Transactional} でなく {@link TransactionTemplate} で張る
 * （{@code @Transactional} だと、外側を別の Bean に分ける必要がある）。呼ぶ側のトランザクションの中から呼ぶと例外にする。
 * 中から呼ぶと本体が呼ぶ側のトランザクションに加わり、払いすぎでも戻す印が付くだけで、呼ぶ側が終わるまで請求のロックと接続が返らず、
 * 失敗の監査も NEVER で弾かれて消えるため。
 */
@Service
public class PaymentAllocationService {

	static final String ACTION = "ALLOCATE_PAYMENT";

	private static final Logger log = LoggerFactory.getLogger(PaymentAllocationService.class);

	private final InvoiceRepository invoices;

	private final PaymentRepository payments;

	private final AllocationRepository allocations;

	private final AuditRecorder audit;

	private final TransactionTemplate tx;

	private final Clock clock;

	public PaymentAllocationService(InvoiceRepository invoices, PaymentRepository payments,
			AllocationRepository allocations, AuditRecorder audit, TransactionTemplate tx, Clock clock) {
		this.invoices = invoices;
		this.payments = payments;
		this.allocations = allocations;
		this.audit = audit;
		this.tx = tx;
		this.clock = clock;
	}

	/**
	 * 入金を記録して、請求に当てる。払いすぎで当てられなければ、入金の記録ごと戻し、失敗だけを監査に残す。無い請求は監査に残さない。
	 * 振込日が受け付けた日より後か下限より前なら、{@link FuturePaidOnException}・{@link PaidOnBeforeMinimumException}
	 * （入力の誤りなので監査に残さない）。振込日は請求を見る前に確かめるので、無い請求でも振込日の誤りが先に返り、請求のロックも取らない。
	 */
	public Allocation receive(long invoiceId, Yen amount, LocalDate paidOn) {
		// 同じ形の確かめが PaymentNotificationService にもある（2 か所。外から呼ばせたい理由は別）。
		// 同じものが 3 回以上出てきたらまとめる、と決めているので、今は共通の部品にしていない。
		if (TransactionSynchronizationManager.isActualTransactionActive()) {
			throw new IllegalStateException("手入力の入金は、トランザクションの外から呼んでください");
		}
		try {
			return tx.execute(status -> allocate(invoiceId, amount, paidOn));
		}
		catch (OverpaymentException e) {
			// 本体はもう戻り、請求のロックと DB の接続を返している。ここで書くので、接続を同時に 2 本持たない
			tryRecordFailure(invoiceId, amount, e);
			throw e;
		}
	}

	private Allocation allocate(long invoiceId, Yen amount, LocalDate paidOn) {
		Payment received = Payment.manual(amount, paidOn, clock.instant());
		// 同じ請求への同時の入金は、ここで1件ずつに並ぶ。先の取引が確定してから、確定後の残高を読む
		Invoice invoice = invoices.findByIdForUpdate(invoiceId)
			.orElseThrow(() -> new InvoiceNotFoundException(invoiceId));
		Payment payment = payments.save(received);
		Allocation allocation = allocations.save(Allocation.apply(payment, invoice, amount));
		audit.recordSuccess(ACTION, invoiceId, payment.getId(), amount);
		return allocation;
	}

	/**
	 * 失敗の監査が書けなくても、払いすぎという元の結果を返す。監査の失敗で元の例外を置き換えない。
	 * 入金は戻すので、お金が届いた記録は、この監査とログ（払いすぎの WARN）にしか残らない。書けなかったときは ERROR のログに残す。
	 */
	private void tryRecordFailure(long invoiceId, Yen amount, OverpaymentException overpayment) {
		try {
			audit.recordFailure(ACTION, invoiceId, amount, overpayment.getMessage());
		}
		catch (RuntimeException auditFailure) {
			log.error("払いすぎの監査を書けませんでした: invoiceId={} requested={} balance={}", invoiceId, amount,
					overpayment.balance(), auditFailure);
		}
	}

}
