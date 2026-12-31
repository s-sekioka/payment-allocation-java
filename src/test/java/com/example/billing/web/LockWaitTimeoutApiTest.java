package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 行のロック（請求・確認待ちの通知）や、同じ通知の先の 1 件の確定を待ちきれなかったとき、デッドロックで戻されたとき。503 を返して何も残さず、同じ要求を送り直せば通る。
 * 待つ間も、無関係な請求は読める。本物の上限（application.properties の 5 秒）を待つので、デッドロックのほかは 1 件に 5 秒ほどかかる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class LockWaitTimeoutApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	DataSource dataSource;

	long customerId;

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@Test
	void アプリの接続はロックを待つ上限が5秒() {
		assertThat(jdbc.queryForObject("select @@session.innodb_lock_wait_timeout", Long.class)).isEqualTo(5);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			/invoices/%d/payments  | {"amount": 1000, "paidOn": "2026-10-01"}
			/payment-notifications | {"provider": "example-pay", "notificationId": "evt_1", "invoiceId": %d, "amount": 1000}
			""")
	void 請求のロックを待ちきれなければ503で何も残さず送り直せば1件だけ入る(String path, String body, CapturedOutput output)
			throws Exception {
		// アプリの接続の数に入らないよう、ロックを持つ側はプールの外に張る。閉じると戻り、ロックを放す
		try (Connection holder = DriverManager.getConnection(TestcontainersConfiguration.MYSQL.getJdbcUrl(), "root",
				TestcontainersConfiguration.MYSQL.getPassword())) {
			holder.setAutoCommit(false);
			try (PreparedStatement lock = holder.prepareStatement("select id from invoice where id = ? for update")) {
				lock.setLong(1, invoiceId);
				lock.executeQuery().close();
			}

			send(path, body).andExpect(status().isServiceUnavailable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andExpect(jsonPath("$.detail").value("ほかの処理と重なったため、記録せずに中止しました。もう一度送ってください"));
		}
		assertLockWarning(output, path.replace("%d", "" + invoiceId), "Lock wait timeout exceeded");
		assertThat(count("payment")).isZero();
		assertThat(count("payment_notification")).isZero();
		assertThat(count("audit_log")).isZero();

		send(path, body).andExpect(status().isCreated());
		assertThat(count("payment")).isEqualTo(1);
		assertThat(jdbc.queryForObject("select balance from invoice where id = ?", Long.class, invoiceId))
			.isEqualTo(9_000);
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', textBlock = """
			/payment-notifications/%n/accept | {"invoiceId": %d} | 201
			/payment-notifications/%n/reject | {}                | 200
			""")
	void 確認待ちの通知のロックを待ちきれなければ503で確認待ちのまま残る(String path, String body, int resendStatus)
			throws Exception {
		send("/payment-notifications", """
				{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": 999999, "amount": 1000}
				""").andExpect(status().isAccepted());
		long notificationId = jdbc.queryForObject("select id from payment_notification", Long.class);
		try (Connection holder = DriverManager.getConnection(TestcontainersConfiguration.MYSQL.getJdbcUrl(), "root",
				TestcontainersConfiguration.MYSQL.getPassword())) {
			holder.setAutoCommit(false);
			try (PreparedStatement lock = holder
				.prepareStatement("select id from payment_notification where id = ? for update")) {
				lock.setLong(1, notificationId);
				lock.executeQuery().close();
			}

			send(path.replace("%n", "" + notificationId), body).andExpect(status().isServiceUnavailable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		}
		assertThat(jdbc.queryForObject("select status from payment_notification", String.class)).isEqualTo("PENDING");
		assertThat(count("payment")).isZero();
		assertThat(count("audit_log")).isZero();

		send(path.replace("%n", "" + notificationId), body).andExpect(status().is(resendStatus));
		assertThat(count("payment")).isEqualTo(resendStatus == 201 ? 1 : 0);
	}

	@Test
	void 同じ通知の先の1件が確定しないまま待ちきれなければ503で送り直せば1件だけ入る() throws Exception {
		String body = """
				{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": %d, "amount": 1000}
				""";
		try (Connection holder = DriverManager.getConnection(TestcontainersConfiguration.MYSQL.getJdbcUrl(), "root",
				TestcontainersConfiguration.MYSQL.getPassword())) {
			holder.setAutoCommit(false);
			try (PreparedStatement first = holder.prepareStatement("insert into payment_notification "
					+ "(provider, notification_id, invoice_id, amount, status, received_at) "
					+ "values ('example-pay', 'evt_1', ?, 1000, 'PENDING', now(6))")) {
				first.setLong(1, invoiceId);
				first.executeUpdate();
			}

			// 一意制約の確かめで待つ。時間切れは重複（DataIntegrityViolationException）ではないので、前の結果を探す側には入らない
			// （入っても前の通知が無く、同じ 503 になる。このテストでは見分けていない）
			send("/payment-notifications", body).andExpect(status().isServiceUnavailable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		}
		assertThat(count("payment_notification")).isZero();
		assertThat(count("payment")).isZero();
		assertThat(count("audit_log")).isZero();

		send("/payment-notifications", body).andExpect(status().isCreated());
		assertThat(count("payment")).isEqualTo(1);
	}

	@Test
	void デッドロックで戻されても503で確認待ちのまま残る(CapturedOutput output) throws Exception {
		send("/payment-notifications", """
				{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": 999999, "amount": 1000}
				""").andExpect(status().isAccepted());
		long notificationId = jdbc.queryForObject("select id from payment_notification", Long.class);
		// 閉じる順は逆順なので、先にロックが放れてから、送ったスレッドの終わりを待つ
		try (ExecutorService pool = Executors.newSingleThreadExecutor();
				Connection holder = DriverManager.getConnection(TestcontainersConfiguration.MYSQL.getJdbcUrl(), "root",
						TestcontainersConfiguration.MYSQL.getPassword())) {
			holder.setAutoCommit(false);
			// MySQL は変更の少ない取引を戻すので、行を実際に変えて、ロックだけのアプリ側が戻されるようにする
			try (PreparedStatement update = holder
				.prepareStatement("update invoice set due_date = due_date + interval 1 day where id = ?")) {
				update.setLong(1, invoiceId);
				update.executeUpdate();
			}
			Future<ResultActions> response = pool
				.submit(() -> send("/payment-notifications/" + notificationId + "/accept", "{\"invoiceId\": %d}"));
			// アプリは通知の行をロックして、請求の行を待つ。そこで通知の行を取りにいくと輪ができる
			waitUntilWaitingForLock(1, List.of(response));
			try (PreparedStatement lock = holder
				.prepareStatement("select id from payment_notification where id = ? for update")) {
				lock.setLong(1, notificationId);
				lock.executeQuery().close();
			}

			MvcResult result = response.get(10, TimeUnit.SECONDS)
				.andExpect(status().isServiceUnavailable())
				.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
				.andReturn();
			// 時間切れ（1205）の 503 で通っていないことを確かめる
			assertThat(NestedExceptionUtils.getMostSpecificCause(result.getResolvedException()))
				.isInstanceOfSatisfying(SQLException.class, e -> assertThat(e.getErrorCode()).isEqualTo(1213));
		}
		assertLockWarning(output, "/payment-notifications/" + notificationId + "/accept", "Deadlock found");
		assertThat(jdbc.queryForObject("select status from payment_notification", String.class)).isEqualTo("PENDING");
		assertThat(count("payment")).isZero();
		assertThat(count("audit_log")).isZero();
	}

	@Test
	void 同じ請求の入金が接続を使い切っても無関係な請求は読める() throws Exception {
		HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
		int max = hikari.getMaximumPoolSize();
		long otherId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
		// 閉じる順は逆順なので、先にロックが放れてから、送ったスレッドの終わりを待つ
		try (ExecutorService pool = Executors.newFixedThreadPool(max);
				Connection holder = DriverManager.getConnection(TestcontainersConfiguration.MYSQL.getJdbcUrl(), "root",
						TestcontainersConfiguration.MYSQL.getPassword())) {
			holder.setAutoCommit(false);
			try (PreparedStatement lock = holder.prepareStatement("select id from invoice where id = ? for update")) {
				lock.setLong(1, invoiceId);
				lock.executeQuery().close();
			}
			List<Future<ResultActions>> responses = new ArrayList<>();
			for (int i = 0; i < max; i++) {
				responses.add(pool.submit(() -> send("/invoices/%d/payments", """
						{"amount": 1000, "paidOn": "2026-10-01"}
						""")));
			}
			// この間は jdbc を使わない（プールの接続を待ってしまう）
			waitUntilWaitingForLock(max, responses);
			assertThat(hikari.getHikariPoolMXBean().getActiveConnections()).isEqualTo(max);

			mvc.perform(get("/invoices/{id}", otherId)).andExpect(status().isOk());

			for (Future<ResultActions> response : responses) {
				response.get(10, TimeUnit.SECONDS).andExpect(status().isServiceUnavailable());
			}
		}
		assertThat(count("payment")).isZero();
	}

	/** {@code waiting} 件の取引が DB でロックを待つまで待つ。数えるのはプールの外の root の接続。 */
	private void waitUntilWaitingForLock(int waiting, List<? extends Future<?>> responses) throws Exception {
		JdbcTemplate root = new JdbcTemplate(new DriverManagerDataSource(TestcontainersConfiguration.MYSQL.getJdbcUrl(),
				"root", TestcontainersConfiguration.MYSQL.getPassword()));
		// ロックの待ちの上限（5 秒）で戻される前に、あきらめる
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(4);
		while (root.queryForObject(
				"select count(distinct requesting_engine_transaction_id) from performance_schema.data_lock_waits",
				Long.class) < waiting) {
			for (Future<?> response : responses) {
				if (response.isDone()) {
					response.get(); // ロックを待つ前に終わった要求の失敗（ExecutionException）をそのまま出す
					fail("要求が、ロックを待たずに終わった");
				}
			}
			if (System.nanoTime() > deadline) {
				fail("要求が、4 秒たってもそろってロックを待たなかった");
			}
			Thread.sleep(20);
		}
	}

	/** アプリの WARN の 1 行に、要求のパスと原因の文がそろう。Hibernate も同じ原因で WARN を出すので、語を別々に探さない。 */
	private static void assertLockWarning(CapturedOutput output, String uri, String cause) {
		assertThat(output.getOut())
			.containsPattern("WARN .*ApiExceptionHandler .*ロックを取れませんでした: uri=" + uri + " 原因=" + cause)
			.doesNotContain("\tat "); // 想定内なので、スタックトレースは出さない
	}

	private ResultActions send(String path, String body) throws Exception {
		return mvc.perform(post(path.replace("%d", "" + invoiceId)).contentType(MediaType.APPLICATION_JSON)
			.content(body.replace("%d", "" + invoiceId)));
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

}
