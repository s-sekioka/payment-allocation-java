package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import com.example.billing.SqlRecorder.Recorded;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentAllocationService;
import com.example.billing.payment.PaymentNotificationService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 一覧と詳細を読む API が、1 回の要求の SQL を 1 つの読むだけのトランザクションで読むことを確かめる。
 * <ul>
 * <li>開いたセッションの数（Hibernate の統計）が 1 つ。トランザクションが無いと、リポジトリを呼ぶたびに別のセッションになり、
 * 1ページ分の ID・全件数・請求・消し込みが別々の時点を読みうる
 * <li>どの SQL も、読むだけのトランザクションの中で出る（{@link SqlRecorder} が SQL を用意したときの状態を残す）
 * </ul>
 * 途中でほかの接続が請求を変えなければ、トランザクションが無くても応答は同じになる。ふつうに応答だけを見るテストでは、外れても気づけない。
 * ID を先に選ぶ検索では、ID を選んだ後に請求を変えて、応答が変更の前のままなことも確かめる。
 */
@SpringBootTest(properties = { "spring.jpa.properties.hibernate.generate_statistics=true", SqlRecorder.PROPERTY })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, MutableClock.Config.class })
class ReadOnlyTransactionTest {

	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 1);

	@Autowired
	MockMvc mvc;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	PaymentAllocationService allocationService;

	@Autowired
	PaymentNotificationService notificationService;

	@Autowired
	EntityManagerFactory emf;

	Statistics statistics;

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		clock.set(Instant.parse("2026-11-02T03:00:00Z"));
		long customerId = customers.save(new Customer("株式会社テスト")).getId();
		// どれも期日を過ぎて残高がある（延滞の一覧にも出る）。3 件を size 2 で読むと、1ページ分の ID・全件数・請求・消し込みの 4 本が出る
		for (int i = 0; i < 3; i++) {
			invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 10, 1).plusDays(i)).getId();
			allocationService.receive(invoiceId, new Yen(1_000), PAID_ON);
		}
		statistics = emf.unwrap(SessionFactory.class).getStatistics();
	}

	@Test
	void 請求の検索は1ページと全件数と消し込みを1つの読むだけのトランザクションで読む() throws Throwable {
		List<Recorded> recorded = 読む(() -> mvc.perform(get("/invoices").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.page.totalElements").value(3)));

		assertThat(recorded).hasSize(4);
		assertThat(statistics.getSessionOpenCount()).isEqualTo(1);
	}

	@Test
	void 請求のIDを選んだ後に別の接続が請求を変えても応答は変える前のまま() throws Throwable {
		List<String> interrupted = new ArrayList<>();

		SqlRecorder.record(sql -> {
			// ID を選んだ後、選んだ請求を取引先と読む SQL の直前
			if (sql.contains(" join customer ") && interrupted.isEmpty()) {
				interrupted.add(sql);
				別の接続で全部の請求を入金済みにする();
			}
		}, () -> mvc.perform(get("/invoices").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(2))
			.andExpect(jsonPath("$.content[*].status").value(everyItem(is("PARTIALLY_PAID"))))
			.andExpect(jsonPath("$.content[*].balance").value(everyItem(is(9_000)))));

		// 割り込んだのは、ID で請求を読む SQL の前。変更はコミットされていて、次の要求には見える
		assertThat(interrupted).singleElement().asString().contains(" where i1_0.id in (");
		mvc.perform(get("/invoices").param("size", "2"))
			.andExpect(jsonPath("$.content[*].status").value(everyItem(is("PAID"))))
			.andExpect(jsonPath("$.content[*].balance").value(everyItem(is(0))));
	}

	@Test
	void 請求の詳細は請求と消し込みを1つの読むだけのトランザクションで読む() throws Throwable {
		List<Recorded> recorded = 読む(() -> mvc.perform(get("/invoices/{id}", invoiceId)).andExpect(status().isOk()));

		assertThat(recorded).hasSize(2);
		assertThat(statistics.getSessionOpenCount()).isEqualTo(1);
	}

	@Test
	void 延滞の一覧は1ページと全件数と消し込みを1つの読むだけのトランザクションで読む() throws Throwable {
		List<Recorded> recorded = 読む(() -> mvc.perform(get("/invoices/overdue").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.page.totalElements").value(3)));

		assertThat(recorded).hasSize(4);
		assertThat(statistics.getSessionOpenCount()).isEqualTo(1);
	}

	@Test
	void 確認待ちの通知の一覧は1ページと全件数を1つの読むだけのトランザクションで読む() throws Throwable {
		for (int i = 0; i < 3; i++) {
			notificationService.receive("example-pay", "evt_" + i, 999_999, new Yen(1_000));
		}

		List<Recorded> recorded = 読む(
				() -> mvc.perform(get("/payment-notifications").param("status", "PENDING").param("size", "2"))
					.andExpect(status().isOk())
					.andExpect(jsonPath("$.page.totalElements").value(3)));

		assertThat(recorded).hasSize(2);
		assertThat(statistics.getSessionOpenCount()).isEqualTo(1);
	}

	/** 要求のトランザクションに混ざらないよう、アプリのプールの外に張った接続で変え、すぐにコミットする。 */
	private static void 別の接続で全部の請求を入金済みにする() {
		MySQLContainer mysql = TestcontainersConfiguration.MYSQL;
		try (Connection other = DriverManager.getConnection(mysql.getJdbcUrl(), mysql.getUsername(),
				mysql.getPassword()); Statement update = other.createStatement()) {
			update.executeUpdate("update invoice set balance = 0, status = 'PAID'");
		}
		catch (SQLException e) {
			throw new IllegalStateException(e);
		}
	}

	/** 要求の間に出た SQL を返す。どの SQL も読むだけのトランザクションの中で出たことを、ここで確かめる。 */
	private List<Recorded> 読む(Executable request) throws Throwable {
		statistics.clear();
		List<Recorded> recorded = SqlRecorder.record(request);
		assertThat(recorded).allSatisfy(sql -> {
			assertThat(sql.inTransaction()).as("トランザクションの中: %s", sql.sql()).isTrue();
			assertThat(sql.readOnly()).as("読むだけ: %s", sql.sql()).isTrue();
		});
		return recorded;
	}

}
