package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;

import javax.sql.DataSource;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.audit.AuditLogRepository;
import com.example.billing.audit.AuditResult;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.money.Yen;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

/**
 * テーマ4: 同じ請求に、接続の上限と同じ数、またはそれを超える数の払いすぎの入金が同時に来たとき（docs/なぜ/テーマ4_障害の調査.md）。
 * 上限を超えた要求は、接続を受け取れずに列に並び、ロックを放して最初の取引が接続を返したら受け取る。直した形では、
 * それも含めて時間切れにならず、失敗の監査がすべて残る。
 * <p>
 * 失敗の監査を本体のトランザクションの中で書くと、ロックを取った取引は、本体の接続を持ったまま監査用にもう 1 本を待つ。
 * 残りの接続は、ロックを待つ取引がすべて持っているので空かず、接続の待ちの時間切れまで止まり、監査は書けずに消える。
 * 時間の長さで判定すると負荷で揺れるので、消えた監査の数で確かめる。止まる時間を短くするため、このクラスだけ
 * 接続の上限と待ち時間を小さくする（既定は 10 本・30 秒）。
 * <p>
 * 順序は時間に頼らず決める。テストが先に請求の行をロックし、同時の取引がすべて接続を持ったまま DB でロックを
 * 待ち始めたのを確かめてから、ロックを放す。
 */
@SpringBootTest(properties = { "spring.datasource.hikari.maximum-pool-size=" + ConnectionStarvationTest.POOL,
		"spring.datasource.hikari.connection-timeout=1000" })
@Import({ TestcontainersConfiguration.class, BrokenAllocationServices.class })
class ConnectionStarvationTest {

	static final int POOL = 3;

	/** 接続の上限を超える要求の数。 */
	private static final int EXTRA = 2;

	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 1);

	@Autowired
	PaymentAllocationService service;

	@Autowired
	BrokenAllocationServices.AuditInsideTransaction auditInsideTransaction;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	CustomerRepository customers;

	@Autowired
	AuditLogRepository auditLogs;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	DataSource dataSource;

	@BeforeEach
	void clean() {
		Tables.clear(jdbc);
	}

	@Test
	void 接続の上限と同じ数の払いすぎが同時に来ても失敗の監査はすべて残る() throws Exception {
		long invoiceId = 請求を作る(1_000);

		払いすぎを同時に送る(invoiceId, 0, id -> service.receive(id, new Yen(2_000), PAID_ON));

		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).hasSize(POOL);
	}

	@Test
	void 接続の上限を超える数の払いすぎが同時に来ても時間切れにならず失敗の監査はすべて残る() throws Exception {
		long invoiceId = 請求を作る(1_000);

		払いすぎを同時に送る(invoiceId, EXTRA, id -> service.receive(id, new Yen(2_000), PAID_ON));

		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).hasSize(POOL + EXTRA);
	}

	@Test
	void 失敗の監査を本体の中で書くと接続が足りず監査が消える() throws Exception {
		long invoiceId = 請求を作る(1_000);

		払いすぎを同時に送る(invoiceId, 0, id -> auditInsideTransaction.receive(id, new Yen(2_000)));

		// 最初にロックを取った取引の監査が、接続を待って時間切れになり消える見込み（件数だけを見る）。
		// その取引が戻って接続を返し、上限を超えた要求も無いので、後の取引は監査を書ける
		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).hasSize(POOL - 1);
	}

	private long 請求を作る(long amount) {
		Customer customer = customers.save(new Customer("株式会社テスト"));
		return invoiceService.create(customer.getId(), new Yen(amount), LocalDate.of(2026, 11, 30)).getId();
	}

	/**
	 * 接続の上限と同じ数の取引を、全部が接続を持ったままロックを待つところまで並べる。{@code extra} が正なら、さらにその数の要求を送り、
	 * 接続を受け取れずに列に並んだのを確かめる。その後ロックを放して、全部が払いすぎで終わることを確かめる。
	 */
	private void 払いすぎを同時に送る(long invoiceId, int extra, LongConsumer receive) throws Exception {
		// ロックを持つ側と、待ちを数える側は、アプリの接続の数に入らないよう、プールの外に root で張る
		String url = TestcontainersConfiguration.MYSQL.getJdbcUrl();
		String password = TestcontainersConfiguration.MYSQL.getPassword();
		JdbcTemplate root = new JdbcTemplate(new DriverManagerDataSource(url, "root", password));
		List<Future<?>> results = new ArrayList<>();
		try (ExecutorService pool = Executors.newFixedThreadPool(POOL + extra);
				Connection holder = DriverManager.getConnection(url, "root", password)) {
			holder.setAutoCommit(false);
			try {
				try (PreparedStatement lock = holder.prepareStatement("select id from invoice where id = ? for update")) {
					lock.setLong(1, invoiceId);
					lock.executeQuery().close();
				}
				for (int i = 0; i < POOL; i++) {
					results.add(pool.submit(() -> receive.accept(invoiceId)));
				}
				waitUntilAllWaitForLock(root, results);
				if (extra > 0) {
					for (int i = 0; i < extra; i++) {
						results.add(pool.submit(() -> receive.accept(invoiceId)));
					}
					waitUntilQueuedForConnection(extra, results);
				}
			}
			finally {
				// 確かめが失敗しても、ロックを放してから抜ける（放さないと、取引が MySQL のロックの待ちの時間切れまで止まる）
				holder.rollback();
			}
			for (Future<?> result : results) {
				try {
					result.get(10, TimeUnit.SECONDS);
					fail("払いすぎなのに当てた");
				}
				catch (ExecutionException e) {
					assertThat(e.getCause()).isInstanceOf(OverpaymentException.class);
				}
			}
		}
	}

	/** 上限を超えた {@code extra} 件が、プールの接続を受け取れずに列に並び、接続はすべて貸し出し中であることを確かめる。 */
	private void waitUntilQueuedForConnection(int extra, List<Future<?>> results) throws Exception {
		HikariPoolMXBean hikari = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (hikari.getThreadsAwaitingConnection() < extra) {
			for (Future<?> result : results) {
				if (result.isDone()) {
					result.get(); // 数がそろう前に終わった要求の失敗（列に並んだ後の接続の時間切れなど。ExecutionException）をそのまま出す
					fail("要求が、接続を待たずに終わった");
				}
			}
			if (System.nanoTime() > deadline) {
				fail("上限を超えた要求が、10 秒たっても列に並ばなかった");
			}
			Thread.sleep(20);
		}
		assertThat(hikari.getThreadsAwaitingConnection()).isEqualTo(extra);
		assertThat(hikari.getActiveConnections()).isEqualTo(POOL);
	}

	private void waitUntilAllWaitForLock(JdbcTemplate root, List<Future<?>> results) throws Exception {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (root.queryForObject(
				"select count(distinct requesting_engine_transaction_id) from performance_schema.data_lock_waits",
				Long.class) < POOL) {
			for (Future<?> result : results) {
				if (result.isDone()) {
					result.get(); // ロックを待つ前に終わった取引の失敗（ExecutionException）をそのまま出す
					fail("取引が、ロックを待たずに終わった");
				}
			}
			if (System.nanoTime() > deadline) {
				fail("同時の取引が、10 秒たってもそろってロックを待たなかった");
			}
			Thread.sleep(20);
		}
	}

}
