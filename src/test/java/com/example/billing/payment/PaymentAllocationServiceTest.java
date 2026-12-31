package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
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
import com.example.billing.audit.AuditRecorder;
import com.example.billing.audit.AuditResult;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceNotFoundException;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.invoice.InvoiceStatus;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.money.Yen;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 消し込みを本物の MySQL で確かめる。
 * テストのメソッドにトランザクションを掛けない（掛けるとサービスのトランザクションがそれに参加してしまい、
 * 確定・戻し・ロックの待ちを確かめられない）。
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class PaymentAllocationServiceTest {

	/** 日付を見ないテストで使う振込日（今日より前ならどの日でもよい）。 */
	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 1);

	/** ロックを持つ側の取引が、放す合図（release）を待つ上限。 */
	private static final long RELEASE_LIMIT_SECONDS = 10;

	/**
	 * ロックを持つ側が放す合図を待つ間に、別の取引を待つ上限（後の取引がロックで待ち始めるまで・入金する側が終わるまで）。
	 * ロックを持つ側の上限（RELEASE_LIMIT_SECONDS）と、アプリの行のロック待ちの上限（application.properties の 5 秒）の、どちらよりも短くする。
	 * 同じだと、どちらの待ちが先に切れるかが競り合いで決まる。持つ側が先に切れてロックが放されたり、待つ側がロック待ちの上限で戻されたりすると、
	 * 確かめたい失敗ではなく別の例外で赤になることがある。
	 */
	private static final long LOCK_WAIT_LIMIT_SECONDS = 4;

	@Autowired
	PaymentAllocationService service;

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
	AuditLogRepository auditLogs;

	@Autowired
	AuditRecorder auditRecorder;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	void clearTables() {
		Tables.clear(jdbc);
	}

	@Test
	void 入金を当てると入金と消し込みと成功の監査が残る() {
		long invoiceId = 請求を作る(10_000);

		service.receive(invoiceId, new Yen(3_000), PAID_ON);

		Invoice invoice = invoices.findById(invoiceId).orElseThrow();
		assertThat(invoice.getBalance()).isEqualTo(new Yen(7_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
		assertThat(payments.count()).isEqualTo(1);
		assertThat(allocations.count()).isEqualTo(1);
		assertThat(auditLogs.findByResult(AuditResult.SUCCESS)).singleElement()
			.extracting(AuditLog::getTargetId)
			.isEqualTo(invoiceId);
	}

	@Test
	void 払いすぎると入金ごと戻すが失敗の監査だけは残る() {
		long invoiceId = 請求を作る(10_000);

		assertThatThrownBy(() -> service.receive(invoiceId, new Yen(10_001), PAID_ON)).isInstanceOf(OverpaymentException.class);

		// 本体のトランザクションは戻る: 入金の行も、請求の残高の変更も残らない
		assertThat(payments.count()).isZero();
		assertThat(allocations.count()).isZero();
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(10_000));
		// 失敗の監査は、本体を戻した後に別のトランザクションで確定しているので残る
		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).singleElement()
			.satisfies(log -> {
				assertThat(log.getTargetId()).isEqualTo(invoiceId);
				assertThat(log.getReason()).contains("10001");
			});
		assertThat(auditLogs.findByResult(AuditResult.SUCCESS)).isEmpty();
	}

	@Test
	void 無い請求には当てない() {
		assertThatThrownBy(() -> service.receive(999_999, new Yen(1_000), PAID_ON)).isInstanceOf(InvoiceNotFoundException.class);

		assertThat(payments.count()).isZero();
	}

	@Test
	void 同じ請求に同時に入金しても残高が合う() throws Exception {
		long invoiceId = 請求を作る(10_000);
		int concurrent = 5;
		CountDownLatch start = new CountDownLatch(1);
		List<Future<Boolean>> results = new ArrayList<>();

		try (ExecutorService pool = Executors.newFixedThreadPool(concurrent)) {
			for (int i = 0; i < concurrent; i++) {
				results.add(pool.submit(() -> {
					start.await();
					try {
						service.receive(invoiceId, new Yen(3_000), PAID_ON);
						return true;
					}
					catch (OverpaymentException e) {
						return false;
					}
				}));
			}
			start.countDown();

			int succeeded = 0;
			for (Future<Boolean> result : results) {
				if (result.get(30, TimeUnit.SECONDS)) {
					succeeded++;
				}
			}
			// 10,000 円に 3,000 円ずつ: 3件は当たり、残り 1,000 円に 3,000 円は当てられない
			assertThat(succeeded).isEqualTo(3);
		}

		Invoice invoice = invoices.findById(invoiceId).orElseThrow();
		assertThat(invoice.getBalance()).isEqualTo(new Yen(1_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
		assertThat(payments.count()).isEqualTo(3);
		assertThat(allocations.findAll()).extracting(Allocation::getAmount).containsExactly(new Yen(3_000), new Yen(3_000), new Yen(3_000));
		assertThat(auditLogs.findByResult(AuditResult.SUCCESS)).hasSize(3);
		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).hasSize(2);
	}

	@Test
	void ロックで待った消し込みは先の取引が確定した後の残高で判断する() throws Exception {
		long invoiceId = 請求を作る(10_000);
		CountDownLatch locked = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			// 先の取引: 請求の行をロックして残高を 1,000 円に減らし、release が開くまで確定しない
			Future<?> earlier = pool.submit(() -> tx.executeWithoutResult(status -> {
				Invoice invoice = invoices.findByIdForUpdate(invoiceId).orElseThrow();
				invoice.applyPayment(new Yen(9_000));
				locked.countDown();
				await(release);
			}));
			Future<Allocation> later;
			try {
				awaitLocked(locked, earlier);

				// 後の取引: 先の取引が確定するまでロックで待ち、確定後の残高 1,000 円を読んで払いすぎと判断する。
				// ロックが無いと、確定前の 10,000 円を読んで当ててしまう。後の取引が先に確定し、その後に先の取引が
				// 請求残高を 1,000 円で書くので、後の入金の分は請求残高に効かない（更新が失われる）
				later = pool.submit(() -> service.receive(invoiceId, new Yen(3_000), PAID_ON));

				// 後の取引がロックで待ち始める（DB に待ちが見える）か、待たずに終わるかのどちらかまで進める。
				// 待ち始めたのを確かめてから先の取引を確定するので、待ち時間の長さには頼らない
				waitUntilLockWaitedOrDone(later);
			}
			finally {
				release.countDown();
			}

			earlier.get(10, TimeUnit.SECONDS);
			assertThatThrownBy(() -> later.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(OverpaymentException.class);
		}

		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(1_000));
		assertThat(payments.count()).isZero();
	}

	@Test
	void 別の請求への入金は互いに待たない() throws Exception {
		long locked = 請求を作る(10_000);
		long other = 請求を作る(10_000);
		CountDownLatch holding = new CountDownLatch(1);
		CountDownLatch release = new CountDownLatch(1);

		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			// 一方の請求の行をロックしたまま止めておく
			Future<?> holder = pool.submit(() -> tx.executeWithoutResult(status -> {
				invoices.findByIdForUpdate(locked).orElseThrow();
				holding.countDown();
				await(release);
			}));
			Future<Allocation> paying = null;
			try {
				assertThat(holding.await(10, TimeUnit.SECONDS)).isTrue();

				// 別の請求への入金は、そのロックを待たずに終わる
				paying = pool.submit(() -> service.receive(other, new Yen(3_000), PAID_ON));
				assertThat(paying.get(LOCK_WAIT_LIMIT_SECONDS, TimeUnit.SECONDS).getAmount()).isEqualTo(new Yen(3_000));
			}
			finally {
				// 確かめが失敗しても、ロックを持つ側をすぐ放す。放さないと、持つ側が放す合図の上限（RELEASE_LIMIT_SECONDS）まで待ってから終わり、
				// PIT ではその待ちが時間切れになる（殺したと数えられ、変異を流す JVM も立て直しになる）
				release.countDown();
				// 確かめが失敗したら、入金する側に割り込む。sleep のような割り込みで抜けられる待ちなら、割り込まないと、入金する側が終わるまで ExecutorService の close が待つ。
				// JDBC の読み込み（ロックの待ち）は割り込みでは解けないが、そのときは上で release を開いたので、持つ側が確定して入金する側も終わる。成功したときは、終わった Future への cancel で何もしない
				if (paying != null) {
					paying.cancel(true);
				}
			}
			holder.get(10, TimeUnit.SECONDS);
		}
	}

	@Test
	void 成功の監査は本体のトランザクションの外から書けない() {
		// recordSuccess は MANDATORY: 本体のトランザクションが無いところから呼ぶと、書かずに弾く
		assertThatThrownBy(() -> auditRecorder.recordSuccess(PaymentAllocationService.ACTION, 1, 1, new Yen(3_000)))
			.isInstanceOf(IllegalTransactionStateException.class);

		assertThat(auditLogs.count()).isZero();
	}

	@Test
	void 失敗の監査は本体のトランザクションの中から書けない() {
		// recordFailure は NEVER: 中から書くと、本体の接続とロックを持ったままもう 1 本の接続を待つ（テーマ4）ので、書かずに弾く
		assertThatThrownBy(() -> tx.executeWithoutResult(
				status -> auditRecorder.recordFailure(PaymentAllocationService.ACTION, 1, new Yen(3_000), "理由")))
			.isInstanceOf(IllegalTransactionStateException.class);

		assertThat(auditLogs.count()).isZero();
	}

	@Test
	void 入金は呼ぶ側のトランザクションの中からは受けない() {
		long invoiceId = 請求を作る(10_000);

		// 中から呼ぶと、払いすぎの失敗の監査を本体の外で書けない
		assertThatThrownBy(() -> tx.executeWithoutResult(status -> service.receive(invoiceId, new Yen(3_000), PAID_ON)))
			.isInstanceOf(IllegalStateException.class)
			.hasMessageContaining("トランザクションの外");

		assertThat(payments.count()).isZero();
	}

	@Test
	void 入金の日時はDBにUTCで入る() {
		long invoiceId = 請求を作る(10_000);
		Instant before = Instant.now().truncatedTo(ChronoUnit.MICROS);

		service.receive(invoiceId, new Yen(3_000), PAID_ON);

		Instant after = Instant.now();
		// エンティティで読み戻すと往復で同じ変換を通り、ずれが見えないので、列の生の値を読む
		String raw = jdbc.queryForObject("select cast(received_at as char) from payment", String.class);
		Instant stored = LocalDateTime.parse(raw.replace(' ', 'T')).toInstant(ZoneOffset.UTC);
		assertThat(stored).isBetween(before, after);
	}

	@Test
	void 成功の監査には入金のIDと金額が残る() {
		long invoiceId = 請求を作る(10_000);

		Allocation allocation = service.receive(invoiceId, new Yen(3_000), PAID_ON);

		assertThat(auditLogs.findByResult(AuditResult.SUCCESS)).singleElement().satisfies(log -> {
			assertThat(log.getPaymentId()).isEqualTo(allocation.getPayment().getId());
			assertThat(log.getAmount()).isEqualTo(new Yen(3_000));
		});
	}

	@Test
	void 失敗の監査には当てようとした金額が残り入金のIDは無い() {
		long invoiceId = 請求を作る(10_000);

		assertThatThrownBy(() -> service.receive(invoiceId, new Yen(10_001), PAID_ON)).isInstanceOf(OverpaymentException.class);

		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).singleElement().satisfies(log -> {
			assertThat(log.getPaymentId()).isNull();
			assertThat(log.getAmount()).isEqualTo(new Yen(10_001));
		});
	}

	private static void await(CountDownLatch latch) {
		try {
			assertThat(latch.await(RELEASE_LIMIT_SECONDS, TimeUnit.SECONDS)).isTrue();
		}
		catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(e);
		}
	}

	private long 請求を作る(long amount) {
		Customer customer = customers.save(new Customer("株式会社テスト"));
		return invoiceService.create(customer.getId(), new Yen(amount), LocalDate.of(2026, 11, 30)).getId();
	}

	private void awaitLocked(CountDownLatch locked, Future<?> earlier) throws Exception {
		// 先の取引がロックを取るまで待つ。取る前に終わった（失敗した）なら、10 秒待たずにその原因を出して止める
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (!locked.await(20, TimeUnit.MILLISECONDS)) {
			if (earlier.isDone()) {
				earlier.get(); // 先の取引の失敗（ExecutionException）をそのまま出す
				fail("先の取引が、ロックを取らずに終わった");
			}
			if (System.nanoTime() > deadline) {
				fail("先の取引が、10 秒たってもロックを取らなかった");
			}
		}
	}

	private void waitUntilLockWaitedOrDone(Future<?> later) throws InterruptedException {
		// アプリの利用者（test）には、performance_schema を読む権限を与えていない（Testcontainers の既定のまま）。ロックの待ちを見るためだけに root で別の接続を張る
		JdbcTemplate root = new JdbcTemplate(new DriverManagerDataSource(TestcontainersConfiguration.MYSQL.getJdbcUrl(),
				"root", TestcontainersConfiguration.MYSQL.getPassword()));
		// 上限は LOCK_WAIT_LIMIT_SECONDS（持つ側の上限より短くする理由は定数の Javadoc）。
		// 持つ側の待ちが先に切れると、後の取引が終わってループを抜け、下の fail に届かないことがある。
		// data_lock_waits はサーバー全体の待ちを数える（テストを順に流す前提。TestcontainersConfiguration）
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(LOCK_WAIT_LIMIT_SECONDS);
		while (!later.isDone()
				&& root.queryForObject("select count(*) from performance_schema.data_lock_waits", Long.class) < 1) {
			if (System.nanoTime() > deadline) {
				// 後の取引に割り込んでから失敗にする。sleep のような割り込みで抜けられる待ちなら、割り込まないと、
				// 後の取引が終わるまで ExecutorService の close が待つ。JDBC の読み込み（ロックの待ち）は割り込みでは
				// 解けないが、そのときは呼ぶ側の finally で release を開くので、先の取引が確定して後の取引も終わる
				later.cancel(true);
				fail("後の取引が、" + LOCK_WAIT_LIMIT_SECONDS + " 秒たっても、ロックで待つことも、終わることもしなかった");
			}
			Thread.sleep(20);
		}
	}

}
