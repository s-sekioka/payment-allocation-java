package com.example.billing.payment;

import java.time.Instant;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;

import com.example.billing.audit.AuditLog;
import com.example.billing.audit.AuditLogRepository;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.money.Yen;
import com.example.billing.time.BusinessDate;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * {@link PaymentAllocationService} を、わざと効かない書き方にした版。テストでだけ使う。
 * どれも本物と同じく Spring の Bean にして、プロキシを通して呼ぶ。
 */
@TestConfiguration(proxyBeanMethods = false)
class BrokenAllocationServices {

	/** 本物の入金の作り方（振込日は受け付けた日と同じ）。ここで見たいのは振込日ではないので、日付は今日にする。 */
	private static Payment manualPaymentNow(Yen amount) {
		Instant now = Instant.now();
		return Payment.manual(amount, BusinessDate.of(now), now);
	}

	@Bean
	SelfInvokedAudit selfInvokedAudit(InvoiceRepository invoices, PaymentRepository payments,
			AuditLogRepository auditLogs) {
		return new SelfInvokedAudit(invoices, payments, auditLogs);
	}

	@Bean
	CheckedOverpayment checkedOverpayment(InvoiceRepository invoices, PaymentRepository payments) {
		return new CheckedOverpayment(invoices, payments);
	}

	@Bean
	NoLock noLock(InvoiceRepository invoices, PaymentRepository payments) {
		return new NoLock(invoices, payments);
	}

	@Bean
	RequiresNewFailureAudit requiresNewFailureAudit(AuditLogRepository auditLogs) {
		return new RequiresNewFailureAudit(auditLogs);
	}

	@Bean
	AuditInsideTransaction auditInsideTransaction(InvoiceRepository invoices, PaymentRepository payments,
			RequiresNewFailureAudit audit) {
		return new AuditInsideTransaction(invoices, payments, audit);
	}

	@Bean
	SynchronizedOnly synchronizedOnly(InvoiceRepository invoices, PaymentRepository payments) {
		return new SynchronizedOnly(invoices, payments);
	}

	/** 失敗の監査を、別の Bean ではなく同じクラスの REQUIRES_NEW のメソッドで書く。 */
	static class SelfInvokedAudit {

		private final InvoiceRepository invoices;

		private final PaymentRepository payments;

		private final AuditLogRepository auditLogs;

		SelfInvokedAudit(InvoiceRepository invoices, PaymentRepository payments, AuditLogRepository auditLogs) {
			this.invoices = invoices;
			this.payments = payments;
			this.auditLogs = auditLogs;
		}

		@Transactional
		public void receive(long invoiceId, Yen amount) {
			Invoice invoice = invoices.findByIdForUpdate(invoiceId).orElseThrow();
			payments.save(manualPaymentNow(amount));
			try {
				invoice.applyPayment(amount);
			}
			catch (OverpaymentException e) {
				// this の呼び出しはプロキシを通らないので、REQUIRES_NEW にならず本体のトランザクションで書かれる
				recordFailure(invoiceId, e.getMessage());
				throw e;
			}
		}

		@Transactional(propagation = Propagation.REQUIRES_NEW)
		public void recordFailure(long invoiceId, String reason) {
			auditLogs.save(AuditLog.failure(PaymentAllocationService.ACTION, invoiceId, Yen.ZERO, reason, Instant.now()));
		}

	}

	/** 払いすぎをチェック例外で知らせる。 */
	static class CheckedOverpayment {

		private final InvoiceRepository invoices;

		private final PaymentRepository payments;

		CheckedOverpayment(InvoiceRepository invoices, PaymentRepository payments) {
			this.invoices = invoices;
			this.payments = payments;
		}

		@Transactional
		public void receive(long invoiceId, Yen amount) throws OverpaidException {
			Invoice invoice = invoices.findByIdForUpdate(invoiceId).orElseThrow();
			payments.save(manualPaymentNow(amount));
			if (amount.isGreaterThan(invoice.getBalance())) {
				// 既定では、チェック例外ではトランザクションを戻さず確定する（rollbackFor の指定が無いため）
				throw new OverpaidException();
			}
			invoice.applyPayment(amount);
		}

	}

	static class OverpaidException extends Exception {

	}

	/**
	 * 請求をロックせずに読む。
	 * 2つの取引が同じ残高を読んだところで揃うように、読んだ直後に {@code afterRead} で待ち合わせる。
	 */
	static class NoLock {

		private final InvoiceRepository invoices;

		private final PaymentRepository payments;

		NoLock(InvoiceRepository invoices, PaymentRepository payments) {
			this.invoices = invoices;
			this.payments = payments;
		}

		@Transactional
		public void receive(long invoiceId, Yen amount, CyclicBarrier afterRead) throws Exception {
			Invoice invoice = invoices.findById(invoiceId).orElseThrow();
			afterRead.await(10, TimeUnit.SECONDS);
			payments.save(manualPaymentNow(amount));
			invoice.applyPayment(amount);
		}

	}

	/**
	 * 請求を DB でロックせず、{@code synchronized} だけで1件ずつに並べる（アプリが1台なら効きそうに見える書き方）。
	 * {@code synchronized} はメソッドを出たところで外れるが、コミットはその後にプロキシが行う。
	 * その隙間に次の取引が入れることを確かめるため、読んだ直後に {@code afterRead} を、コミットの直前に {@code beforeCommit} を呼ぶ。
	 */
	static class SynchronizedOnly {

		private final InvoiceRepository invoices;

		private final PaymentRepository payments;

		SynchronizedOnly(InvoiceRepository invoices, PaymentRepository payments) {
			this.invoices = invoices;
			this.payments = payments;
		}

		@Transactional
		public synchronized void receive(long invoiceId, Yen amount, Runnable afterRead, Runnable beforeCommit) {
			TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
				@Override
				public void beforeCommit(boolean readOnly) {
					beforeCommit.run();
				}
			});
			Invoice invoice = invoices.findById(invoiceId).orElseThrow();
			afterRead.run();
			payments.save(manualPaymentNow(amount));
			invoice.applyPayment(amount);
		}

	}

	/** テーマ1の失敗の監査の書き方。別の Bean の REQUIRES_NEW で、本体のトランザクションの中から書く。 */
	static class RequiresNewFailureAudit {

		private final AuditLogRepository auditLogs;

		RequiresNewFailureAudit(AuditLogRepository auditLogs) {
			this.auditLogs = auditLogs;
		}

		@Transactional(propagation = Propagation.REQUIRES_NEW)
		public void recordFailure(long invoiceId, Yen amount, String reason) {
			auditLogs.save(AuditLog.failure(PaymentAllocationService.ACTION, invoiceId, amount, reason, Instant.now()));
		}

	}

	/**
	 * テーマ4で直す前の形。請求のロックと本体の接続を持ったまま、失敗の監査のためにもう 1 本の接続を取りに行く。
	 * 監査が書けなかったときは、本物と同じく、元の払いすぎを返す。
	 */
	static class AuditInsideTransaction {

		private final InvoiceRepository invoices;

		private final PaymentRepository payments;

		private final RequiresNewFailureAudit audit;

		AuditInsideTransaction(InvoiceRepository invoices, PaymentRepository payments, RequiresNewFailureAudit audit) {
			this.invoices = invoices;
			this.payments = payments;
			this.audit = audit;
		}

		@Transactional
		public void receive(long invoiceId, Yen amount) {
			Invoice invoice = invoices.findByIdForUpdate(invoiceId).orElseThrow();
			payments.save(manualPaymentNow(amount));
			try {
				invoice.applyPayment(amount);
			}
			catch (OverpaymentException e) {
				try {
					audit.recordFailure(invoiceId, amount, e.getMessage());
				}
				catch (RuntimeException auditFailure) {
					// 接続の待ちの時間切れ。本物はここで ERROR のログを出す
				}
				throw e;
			}
		}

	}

}
