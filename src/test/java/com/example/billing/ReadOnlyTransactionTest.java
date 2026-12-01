package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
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

/**
 * 一覧と詳細を読む API が、1 回の要求の SQL を 1 つの読むだけのトランザクションで読むことを確かめる。
 * <ul>
 * <li>開いたセッションの数（Hibernate の統計）が 1 つ。トランザクションが無いと、リポジトリを呼ぶたびに別のセッションになり、
 * 1ページ・全件数と、消し込みが別々の時点を読みうる
 * <li>どの SQL も、読むだけのトランザクションの中で出る（{@link SqlRecorder} が SQL を用意したときの状態を残す）
 * </ul>
 * 今は関連をすべて結合して読んでいるので、トランザクションが無くても応答は同じになる。応答だけを見るテストでは、外れても気づけない。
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
		// どれも期日を過ぎて残高がある（延滞の一覧にも出る）。3 件を size 2 で読むと、1ページ・全件数・消し込みの 3 本が出る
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

		assertThat(recorded).hasSize(3);
		assertThat(statistics.getSessionOpenCount()).isEqualTo(1);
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

		assertThat(recorded).hasSize(3);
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
