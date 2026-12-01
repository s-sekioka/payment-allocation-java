package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.audit.AuditLog;
import com.example.billing.audit.AuditLogRepository;
import com.example.billing.audit.AuditResult;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceNotFoundException;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.invoice.InvoiceStatus;
import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentNotificationService.Receipt;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 決済の通知の受け口を本物の MySQL で確かめる。同じ通知が2回（同時にも）届いても、入金は1件にする。
 * テストのメソッドにトランザクションを掛けない（掛けると一意制約の待ちと確定を確かめられない）。
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentNotificationServiceTest {

	private static final String PROVIDER = "example-pay";

	@Autowired
	PaymentNotificationService service;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceRepository invoices;

	@Autowired
	PaymentRepository payments;

	@Autowired
	AllocationRepository allocations;

	@Autowired
	PaymentNotificationRepository notifications;

	@Autowired
	AuditLogRepository auditLogs;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	TransactionTemplate tx;

	@BeforeEach
	void clearTables() {
		Tables.clear(jdbc);
	}

	@Test
	void 通知を受けると入金を記録して請求に当てる() {
		long invoiceId = 請求を作る(10_000);

		Receipt receipt = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));

		assertThat(receipt.duplicate()).isFalse();
		assertThat(receipt.allocatedAmount()).isEqualTo(new Yen(3_000));
		assertThat(receipt.unallocatedAmount()).isEqualTo(Yen.ZERO);
		Invoice invoice = invoices.findById(invoiceId).orElseThrow();
		assertThat(invoice.getBalance()).isEqualTo(new Yen(7_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
		assertThat(jdbc.queryForObject("select source from payment where id = ?", String.class, receipt.paymentId()))
			.isEqualTo("NOTIFICATION");
		assertThat(allocations.count()).isEqualTo(1);
		assertThat(auditLogs.findByResult(AuditResult.SUCCESS)).singleElement()
			.satisfies(log -> {
				assertThat(log.getTargetId()).isEqualTo(invoiceId);
				assertThat(log.getPaymentId()).isEqualTo(receipt.paymentId());
			});
	}

	@Test
	void 請求残高より多く届いたら残高まで当てて残りは入金に残す() {
		long invoiceId = 請求を作る(10_000);

		Receipt receipt = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(12_000));

		assertThat(receipt.amount()).isEqualTo(new Yen(12_000));
		assertThat(receipt.allocatedAmount()).isEqualTo(new Yen(10_000));
		assertThat(receipt.unallocatedAmount()).isEqualTo(new Yen(2_000));
		assertThat(invoices.findById(invoiceId).orElseThrow().getStatus()).isEqualTo(InvoiceStatus.PAID);
		assertThat(payments.findById(receipt.paymentId()).orElseThrow().getUnallocatedAmount()).isEqualTo(new Yen(2_000));
		// 監査の金額は届いた額
		assertThat(auditLogs.findAll()).singleElement().extracting(AuditLog::getAmount).isEqualTo(new Yen(12_000));
	}

	@Test
	void 請求残高ちょうどの通知で入金済みになる() {
		long invoiceId = 請求を作る(10_000);

		Receipt receipt = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(10_000));

		assertThat(receipt.allocatedAmount()).isEqualTo(new Yen(10_000));
		assertThat(receipt.unallocatedAmount()).isEqualTo(Yen.ZERO);
		assertThat(invoices.findById(invoiceId).orElseThrow().getStatus()).isEqualTo(InvoiceStatus.PAID);
	}

	@Test
	void 入金済みの請求に届いたら当てずに全額を入金に残す() {
		long invoiceId = 請求を作る(10_000);
		service.receive(PROVIDER, "evt_1", invoiceId, new Yen(10_000));

		Receipt receipt = service.receive(PROVIDER, "evt_2", invoiceId, new Yen(3_000));

		assertThat(receipt.allocatedAmount()).isEqualTo(Yen.ZERO);
		assertThat(receipt.unallocatedAmount()).isEqualTo(new Yen(3_000));
		assertThat(payments.count()).isEqualTo(2);
		assertThat(allocations.count()).isEqualTo(1);
	}

	@Test
	void 同じ通知が2回届いても入金は1件で2回目は前の結果を返す() {
		long invoiceId = 請求を作る(10_000);
		Receipt first = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));

		Receipt second = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));

		assertThat(second.duplicate()).isTrue();
		assertThat(second).usingRecursiveComparison().ignoringFields("duplicate").isEqualTo(first);
		assertThat(payments.count()).isEqualTo(1);
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
		assertThat(auditLogs.count()).isEqualTo(1);
	}

	@Test
	void 請求残高より多く届いた通知の2回目も当てた額とまだ当てていない額は前と同じ() {
		long invoiceId = 請求を作る(10_000);
		Receipt first = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(12_000));

		Receipt second = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(12_000));

		assertThat(second.duplicate()).isTrue();
		assertThat(second.allocatedAmount()).isEqualTo(new Yen(10_000));
		assertThat(second.unallocatedAmount()).isEqualTo(new Yen(2_000));
		assertThat(second).usingRecursiveComparison().ignoringFields("duplicate").isEqualTo(first);
		assertThat(payments.count()).isEqualTo(1);
		assertThat(allocations.count()).isEqualTo(1);
	}

	@Test
	void 同じ通知が同時に届いても入金は1件() throws Exception {
		long invoiceId = 請求を作る(10_000);
		int concurrent = 5;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<Receipt>> results = new ArrayList<>();

		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (int i = 0; i < concurrent; i++) {
				results.add(pool.submit(() -> {
					start.await();
					return service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));
				}));
			}
			start.countDown();

			List<Receipt> receipts = new ArrayList<>();
			for (Future<Receipt> result : results) {
				receipts.add(result.get(30, TimeUnit.SECONDS));
			}
			assertThat(receipts).filteredOn(receipt -> !receipt.duplicate()).hasSize(1);
			assertThat(receipts).extracting(Receipt::paymentId).containsOnly(receipts.getFirst().paymentId());
		}

		assertThat(notifications.count()).isEqualTo(1);
		assertThat(payments.count()).isEqualTo(1);
		assertThat(allocations.count()).isEqualTo(1);
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
	}

	@Test
	void 同じ請求に別の通知が同時に届いても請求残高と当てていない額が合う() throws Exception {
		long invoiceId = 請求を作る(10_000);
		int concurrent = 5;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<Receipt>> results = new ArrayList<>();

		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (int i = 0; i < concurrent; i++) {
				String notificationId = "evt_" + i;
				results.add(pool.submit(() -> {
					start.await();
					return service.receive(PROVIDER, notificationId, invoiceId, new Yen(3_000));
				}));
			}
			start.countDown();
			for (Future<Receipt> result : results) {
				result.get(30, TimeUnit.SECONDS);
			}
		}

		// 10,000 円に 3,000 円が5件: 当てたのは合わせて 10,000 円、残りの 5,000 円は入金に残る
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(Yen.ZERO);
		assertThat(allocations.findAll()).extracting(Allocation::getAmount)
			.containsExactlyInAnyOrder(new Yen(3_000), new Yen(3_000), new Yen(3_000), new Yen(1_000));
		assertThat(payments.findAll()).extracting(Payment::getUnallocatedAmount)
			.containsExactlyInAnyOrder(new Yen(0), new Yen(0), new Yen(0), new Yen(2_000), new Yen(3_000));
	}

	@Test
	void 同じ通知のIDで中身が違えば拒否して前の記録は変えない() {
		long invoiceId = 請求を作る(10_000);
		Receipt first = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));

		assertThatThrownBy(() -> service.receive(PROVIDER, "evt_1", invoiceId, new Yen(4_000)))
			.isInstanceOf(NotificationConflictException.class);

		assertThat(payments.findAll()).singleElement().extracting(Payment::getId).isEqualTo(first.paymentId());
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
	}

	@Test
	void 同じ通知のIDで請求が違っても拒否する() {
		long invoiceId = 請求を作る(10_000);
		long otherInvoiceId = 請求を作る(10_000);
		service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));

		assertThatThrownBy(() -> service.receive(PROVIDER, "evt_1", otherInvoiceId, new Yen(3_000)))
			.isInstanceOf(NotificationConflictException.class);

		assertThat(invoices.findById(otherInvoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(10_000));
	}

	@Test
	void 決済サービスが違えば同じ通知のIDでも別の通知() {
		long invoiceId = 請求を作る(10_000);
		service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000));

		Receipt other = service.receive("other-pay", "evt_1", invoiceId, new Yen(3_000));

		assertThat(other.duplicate()).isFalse();
		assertThat(payments.count()).isEqualTo(2);
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(4_000));
	}

	@Test
	void 無い請求への通知は入金にせず確認待ちで残す() {
		Receipt receipt = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000));

		assertThat(receipt.status()).isEqualTo(NotificationStatus.PENDING);
		assertThat(receipt.paymentId()).isNull();
		assertThat(receipt.allocatedAmount()).isNull();
		assertThat(receipt.unallocatedAmount()).isNull();
		assertThat(receipt.amount()).isEqualTo(new Yen(3_000));
		assertThat(receipt.duplicate()).isFalse();
		assertThat(notifications.findAll()).singleElement()
			.satisfies(n -> {
				assertThat(n.getStatus()).isEqualTo(NotificationStatus.PENDING);
				assertThat(n.getInvoiceId()).isEqualTo(999_999);
				assertThat(n.getAmount()).isEqualTo(new Yen(3_000));
			});
		assertThat(payments.count()).isZero();
		assertThat(auditLogs.count()).isZero();
	}

	@Test
	void 確認待ちの通知が送り直されたら確認待ちのまま前の結果を返す() {
		Receipt first = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000));

		Receipt second = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000));

		assertThat(second.duplicate()).isTrue();
		assertThat(second).usingRecursiveComparison().ignoringFields("duplicate").isEqualTo(first);
		assertThat(notifications.count()).isEqualTo(1);
		assertThat(payments.count()).isZero();
	}

	@Test
	void 大文字小文字だけ違う通知のIDは別の通知() {
		long invoiceId = 請求を作る(10_000);
		service.receive(PROVIDER, "evt_aB", invoiceId, new Yen(3_000));

		Receipt other = service.receive(PROVIDER, "evt_Ab", invoiceId, new Yen(3_000));

		assertThat(other.duplicate()).isFalse();
		assertThat(payments.count()).isEqualTo(2);
	}

	@Test
	void 呼ぶ側のトランザクションの中から呼ぶと何もせずに例外() {
		long invoiceId = 請求を作る(10_000);

		assertThatThrownBy(() -> tx.executeWithoutResult(status -> service.receive(PROVIDER, "evt_1", invoiceId,
				new Yen(3_000))))
			.isInstanceOf(IllegalStateException.class);

		assertThat(notifications.count()).isZero();
		assertThat(payments.count()).isZero();
	}

	@Test
	void 認める退けるも呼ぶ側のトランザクションの中から呼ぶと何もせずに例外() {
		long invoiceId = 請求を作る(10_000);
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();

		assertThatThrownBy(() -> tx.executeWithoutResult(status -> service.accept(id, invoiceId)))
			.isInstanceOf(IllegalStateException.class);
		assertThatThrownBy(() -> tx.executeWithoutResult(status -> service.reject(id)))
			.isInstanceOf(IllegalStateException.class);

		assertThat(notifications.findById(id).orElseThrow().getStatus()).isEqualTo(NotificationStatus.PENDING);
		assertThat(payments.count()).isZero();
	}

	@Test
	void 確認待ちの通知を認めると選んだ請求で入金にして当てる() {
		long invoiceId = 請求を作る(10_000);
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();

		Receipt receipt = service.accept(id, invoiceId);

		assertThat(receipt.status()).isEqualTo(NotificationStatus.PROCESSED);
		assertThat(receipt.duplicate()).isFalse();
		assertThat(receipt.invoiceId()).isEqualTo(invoiceId);
		assertThat(receipt.allocatedAmount()).isEqualTo(new Yen(3_000));
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
		assertThat(notifications.findById(id).orElseThrow())
			.satisfies(n -> {
				assertThat(n.getStatus()).isEqualTo(NotificationStatus.PROCESSED);
				assertThat(n.getAppliedInvoiceId()).isEqualTo(invoiceId);
				assertThat(n.getInvoiceId()).isEqualTo(999_999);
			});
		assertThat(jdbc.queryForObject("select action from audit_log", String.class))
			.isEqualTo(PaymentNotificationService.ACTION_ACCEPT);
		assertThat(auditLogs.findAll()).singleElement()
			.satisfies(log -> {
				assertThat(log.getTargetId()).isEqualTo(invoiceId);
				assertThat(log.getPaymentId()).isEqualTo(receipt.paymentId());
				assertThat(log.getAmount()).isEqualTo(new Yen(3_000));
			});
	}

	@Test
	void 同じ請求で2回認めても入金は1件で2回目は前の結果を返す() {
		long invoiceId = 請求を作る(10_000);
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		Receipt first = service.accept(id, invoiceId);

		Receipt second = service.accept(id, invoiceId);

		assertThat(second.duplicate()).isTrue();
		assertThat(second).usingRecursiveComparison().ignoringFields("duplicate").isEqualTo(first);
		assertThat(payments.count()).isEqualTo(1);
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
	}

	@Test
	void 確認待ちの通知を同時に認めても入金は1件() throws Exception {
		long invoiceId = 請求を作る(10_000);
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		int concurrent = 5;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<Receipt>> results = new ArrayList<>();

		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (int i = 0; i < concurrent; i++) {
				results.add(pool.submit(() -> {
					start.await();
					return service.accept(id, invoiceId);
				}));
			}
			start.countDown();

			List<Receipt> receipts = new ArrayList<>();
			for (Future<Receipt> result : results) {
				receipts.add(result.get(30, TimeUnit.SECONDS));
			}
			assertThat(receipts).filteredOn(receipt -> !receipt.duplicate()).hasSize(1);
		}

		assertThat(payments.count()).isEqualTo(1);
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
	}

	@Test
	void 別の確認待ちの通知を同じ請求で同時に認めても請求残高と当てていない額が合う() throws Exception {
		long invoiceId = 請求を作る(10_000);
		int concurrent = 5;
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < concurrent; i++) {
			ids.add(service.receive(PROVIDER, "evt_" + i, 999_999, new Yen(3_000)).id());
		}
		CountDownLatch start = new CountDownLatch(1);
		List<Future<Receipt>> results = new ArrayList<>();

		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (long id : ids) {
				results.add(pool.submit(() -> {
					start.await();
					return service.accept(id, invoiceId);
				}));
			}
			start.countDown();

			List<Receipt> receipts = new ArrayList<>();
			for (Future<Receipt> result : results) {
				receipts.add(result.get(30, TimeUnit.SECONDS));
			}
			assertThat(receipts).extracting(Receipt::duplicate).containsOnly(false);
		}

		// 10,000 円に 3,000 円が5件: 当てたのは合わせて 10,000 円、残りの 5,000 円は入金に残る
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(Yen.ZERO);
		assertThat(allocations.findAll().stream().map(Allocation::getAmount).reduce(Yen.ZERO, Yen::plus))
			.isEqualTo(new Yen(10_000));
		assertThat(payments.findAll()).extracting(Payment::getUnallocatedAmount)
			.containsExactlyInAnyOrder(new Yen(0), new Yen(0), new Yen(0), new Yen(2_000), new Yen(3_000));
	}

	@Test
	void 入金にした通知を別の請求で認めようとすると拒否する() {
		long invoiceId = 請求を作る(10_000);
		long otherInvoiceId = 請求を作る(10_000);
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		service.accept(id, invoiceId);

		assertThatThrownBy(() -> service.accept(id, otherInvoiceId)).isInstanceOf(NotificationStateException.class);

		assertThat(payments.count()).isEqualTo(1);
		assertThat(invoices.findById(otherInvoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(10_000));
	}

	@Test
	void 無い請求で認めようとすると確認待ちのまま() {
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();

		assertThatThrownBy(() -> service.accept(id, 888_888)).isInstanceOf(InvoiceNotFoundException.class);

		assertThat(notifications.findById(id).orElseThrow().getStatus()).isEqualTo(NotificationStatus.PENDING);
		assertThat(payments.count()).isZero();
	}

	@Test
	void 確認待ちでない通知は無い請求で認めようとしても409() {
		long invoiceId = 請求を作る(10_000);
		long processed = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000)).id();
		long rejected = service.receive(PROVIDER, "evt_2", 999_999, new Yen(3_000)).id();
		service.reject(rejected);

		// 請求があるかを見る前に状態で止まる（InvoiceNotFoundException にはならない）
		assertThatThrownBy(() -> service.accept(processed, 888_888)).isInstanceOf(NotificationStateException.class);
		assertThatThrownBy(() -> service.accept(rejected, 888_888)).isInstanceOf(NotificationStateException.class);

		assertThat(notifications.findById(processed).orElseThrow().getStatus())
			.isEqualTo(NotificationStatus.PROCESSED);
		assertThat(notifications.findById(rejected).orElseThrow().getStatus()).isEqualTo(NotificationStatus.REJECTED);
		assertThat(payments.count()).isEqualTo(1);
	}

	@Test
	void 無い通知は認めることも退けることもできない() {
		assertThatThrownBy(() -> service.accept(777_777, 1)).isInstanceOf(NotificationNotFoundException.class);
		assertThatThrownBy(() -> service.reject(777_777)).isInstanceOf(NotificationNotFoundException.class);
	}

	@Test
	void 認めた後に同じ通知が送り直されたら入金にした結果を返す() {
		long invoiceId = 請求を作る(10_000);
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		Receipt accepted = service.accept(id, invoiceId);

		Receipt resent = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000));

		assertThat(resent.duplicate()).isTrue();
		assertThat(resent).usingRecursiveComparison().ignoringFields("duplicate").isEqualTo(accepted);
		assertThat(payments.count()).isEqualTo(1);
	}

	@Test
	void 確認待ちの通知を退けるとお金は動かず監査に残る() {
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();

		Receipt receipt = service.reject(id);

		assertThat(receipt.status()).isEqualTo(NotificationStatus.REJECTED);
		assertThat(receipt.paymentId()).isNull();
		assertThat(receipt.allocatedAmount()).isNull();
		assertThat(receipt.unallocatedAmount()).isNull();
		assertThat(receipt.duplicate()).isFalse();
		assertThat(notifications.findById(id).orElseThrow().getStatus()).isEqualTo(NotificationStatus.REJECTED);
		assertThat(payments.count()).isZero();
		assertThat(jdbc.queryForObject("select action from audit_log", String.class))
			.isEqualTo(PaymentNotificationService.ACTION_REJECT);
		assertThat(auditLogs.findAll()).singleElement()
			.satisfies(log -> {
				assertThat(log.getTargetId()).isEqualTo(999_999);
				assertThat(log.getPaymentId()).isNull();
				assertThat(log.getAmount()).isEqualTo(new Yen(3_000));
				assertThat(log.getReason()).contains(PROVIDER + "/evt_1");
			});
	}

	@Test
	void 二回退けても同じ結果で監査は1件() {
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		Receipt first = service.reject(id);

		Receipt second = service.reject(id);

		assertThat(second.duplicate()).isTrue();
		assertThat(second).usingRecursiveComparison().ignoringFields("duplicate").isEqualTo(first);
		assertThat(auditLogs.count()).isEqualTo(1);
	}

	@Test
	void 確認待ちの通知を同時に退けても監査は1件() throws Exception {
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		int concurrent = 5;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<Receipt>> results = new ArrayList<>();

		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (int i = 0; i < concurrent; i++) {
				results.add(pool.submit(() -> {
					start.await();
					return service.reject(id);
				}));
			}
			start.countDown();

			List<Receipt> receipts = new ArrayList<>();
			for (Future<Receipt> result : results) {
				receipts.add(result.get(30, TimeUnit.SECONDS));
			}
			assertThat(receipts).filteredOn(receipt -> !receipt.duplicate()).hasSize(1);
		}

		assertThat(jdbc.queryForObject("select count(*) from audit_log where action = ?", Integer.class,
				PaymentNotificationService.ACTION_REJECT)).isEqualTo(1);
		assertThat(notifications.findById(id).orElseThrow().getStatus()).isEqualTo(NotificationStatus.REJECTED);
	}

	@Test
	void 入金にした通知は退けられず退けた通知は認められない() {
		long invoiceId = 請求を作る(10_000);
		long processed = service.receive(PROVIDER, "evt_1", invoiceId, new Yen(3_000)).id();
		long rejected = service.receive(PROVIDER, "evt_2", 999_999, new Yen(3_000)).id();
		service.reject(rejected);

		assertThatThrownBy(() -> service.reject(processed)).isInstanceOf(NotificationStateException.class);
		assertThatThrownBy(() -> service.accept(rejected, invoiceId)).isInstanceOf(NotificationStateException.class);

		assertThat(notifications.findById(processed).orElseThrow().getStatus())
			.isEqualTo(NotificationStatus.PROCESSED);
		assertThat(notifications.findById(rejected).orElseThrow().getStatus()).isEqualTo(NotificationStatus.REJECTED);
		assertThat(payments.count()).isEqualTo(1);
	}

	@Test
	void 退けた後に同じ通知が送り直されたら退けたまま返す() {
		long id = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		service.reject(id);

		Receipt resent = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000));

		assertThat(resent.status()).isEqualTo(NotificationStatus.REJECTED);
		assertThat(resent.paymentId()).isNull();
		assertThat(resent.allocatedAmount()).isNull();
		assertThat(resent.unallocatedAmount()).isNull();
		assertThat(resent.duplicate()).isTrue();
		assertThat(payments.count()).isZero();
	}

	@Test
	void 確認待ちの一覧には確認待ちの通知だけが受けた順に並ぶ() {
		long invoiceId = 請求を作る(10_000);
		long first = service.receive(PROVIDER, "evt_1", 999_999, new Yen(3_000)).id();
		service.receive(PROVIDER, "evt_2", invoiceId, new Yen(3_000));
		long rejected = service.receive(PROVIDER, "evt_3", 999_999, new Yen(3_000)).id();
		service.reject(rejected);
		long last = service.receive(PROVIDER, "evt_4", 999_999, new Yen(3_000)).id();

		assertThat(service.pending(0, 20).getContent()).extracting(PaymentNotification::getId).containsExactly(first, last);
	}

	@Test
	void 一意制約のほかの失敗は重複と取り違えずにそのまま投げる() {
		long invoiceId = 請求を作る(10_000);

		// 通知の ID は 100 文字まで（API では 400 で止める）。サービスを直接呼んで、DB で止まる失敗を起こす
		assertThatThrownBy(() -> service.receive(PROVIDER, "x".repeat(101), invoiceId, new Yen(3_000)))
			.isInstanceOf(DataIntegrityViolationException.class);

		assertThat(payments.count()).isZero();
	}

	private long 請求を作る(long amount) {
		Customer customer = customers.save(new Customer("株式会社テスト"));
		return invoiceService.create(customer.getId(), new Yen(amount), LocalDate.of(2026, 11, 30)).getId();
	}

}
