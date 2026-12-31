package com.example.billing.invoicesearch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Set;

import com.example.billing.MutableClock;
import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.invoicesearch.BrokenInvoiceSearches.PerInvoiceFetch;
import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentAllocationService;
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
 * 請求の一覧を読む SQL の数を、Hibernate の統計（JDBC の文を用意した数）で数える。
 * 本物は1ページの件数によらず一定で、わざと N+1 にした版（{@link PerInvoiceFetch}）は件数に比例して増える。
 * 請求ごとに別の取引先と、2件の入金（別々の入金）を当てておき、関連を1件ずつ読むと SQL が増える形にする。
 */
@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, BrokenInvoiceSearches.class, MutableClock.Config.class })
class InvoiceSearchQueryCountTest {

	/** 日付を見ないテストで使う振込日（今日より前ならどの日でもよい）。 */
	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 1);

	private static final int INVOICES = 20;

	private static final InvoiceSearchCondition NO_CONDITION = new InvoiceSearchCondition(Set.of(), null, null);

	@Autowired
	MockMvc mvc;

	@Autowired
	PerInvoiceFetch perInvoiceFetch;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	PaymentAllocationService allocationService;

	@Autowired
	EntityManagerFactory emf;

	@Autowired
	MutableClock clock;

	@Autowired
	JdbcTemplate jdbc;

	Statistics statistics;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		clock.set(Instant.parse("2026-11-02T03:00:00Z"));
		for (int i = 0; i < INVOICES; i++) {
			long customerId = customers.save(new Customer("取引先" + i)).getId();
			long invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30).plusDays(i)).getId();
			allocationService.receive(invoiceId, new Yen(1_000), PAID_ON);
			allocationService.receive(invoiceId, new Yen(2_000), PAID_ON);
		}
		statistics = emf.unwrap(SessionFactory.class).getStatistics();
	}

	@Test
	void 一覧のSQLの数は1ページの件数によらず4本() throws Throwable {
		// どちらもページが埋まるので、全件数を数える SQL も出る
		long one = SQLの数(() -> mvc.perform(get("/invoices").param("size", "1"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.content[0].allocations.length()").value(2)));
		long twenty = SQLの数(() -> mvc.perform(get("/invoices").param("size", "20"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(INVOICES))
			.andExpect(jsonPath("$.content[19].customerName").value("取引先19"))
			.andExpect(jsonPath("$.content[19].allocations.length()").value(2)));

		// 1ページ分の請求の ID・全件数・請求（取引先を結合、ID を IN で）・消し込み（入金を結合、1ページ分の請求の ID を IN で）
		assertThat(one).isEqualTo(4);
		assertThat(twenty).isEqualTo(4);
	}

	@Test
	void ページが埋まらなければ全件数のSQLを省くので3本() throws Throwable {
		// 20件しか無いのに 21件のページを頼むと、Spring Data は全件数を数えずに 20 と分かる
		long count = SQLの数(() -> mvc.perform(get("/invoices").param("size", "21"))
			.andExpect(jsonPath("$.content.length()").value(INVOICES))
			.andExpect(jsonPath("$.page.totalElements").value(INVOICES)));

		assertThat(count).isEqualTo(3);
	}

	@Test
	void 請求が無ければ請求の本体と消し込みを読まないので2本() throws Throwable {
		long count = SQLの数(() -> mvc.perform(get("/invoices").param("page", "1").param("size", "20"))
			.andExpect(jsonPath("$.content.length()").value(0)));

		// 1ページ分の請求の ID（空）と全件数。空のページで読み飛ばしがあると、Spring Data は全件数を数える
		assertThat(count).isEqualTo(2);
	}

	@Test
	void 延滞の一覧のSQLの数も1ページの件数によらず4本() throws Throwable {
		// 期日は 2026-11-30 から 20 日分。日本の 2027-01-01 には全部が延滞（どれも一部入金で残高がある）
		clock.set(Instant.parse("2027-01-01T03:00:00Z"));

		long one = SQLの数(() -> mvc.perform(get("/invoices/overdue").param("size", "1"))
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.content[0].allocations.length()").value(2)));
		long twenty = SQLの数(() -> mvc.perform(get("/invoices/overdue").param("size", "20"))
			.andExpect(jsonPath("$.content.length()").value(INVOICES))
			.andExpect(jsonPath("$.content[19].customerName").value("取引先19"))
			.andExpect(jsonPath("$.content[19].allocations.length()").value(2)));

		assertThat(one).isEqualTo(4);
		assertThat(twenty).isEqualTo(4);
	}

	@Test
	void 延滞の一覧を取引先で絞ってもSQLの数は1ページの件数によらず3本() throws Throwable {
		// 取引先0 の延滞の請求を 20 件にする（もとからある 1 件に 19 件を足す。どれも一部入金で残高がある）
		long customerId = jdbc.queryForObject("select id from customer where name = '取引先0'", Long.class);
		for (int i = 1; i < INVOICES; i++) {
			long invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30).plusDays(i)).getId();
			allocationService.receive(invoiceId, new Yen(1_000), PAID_ON);
			allocationService.receive(invoiceId, new Yen(2_000), PAID_ON);
		}
		clock.set(Instant.parse("2027-01-01T03:00:00Z"));

		long one = SQLの数(() -> mvc.perform(get("/invoices/overdue").param("customerId", String.valueOf(customerId))
			.param("size", "1"))
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.page.totalElements").value(INVOICES)));
		long twenty = SQLの数(() -> mvc.perform(get("/invoices/overdue").param("customerId", String.valueOf(customerId))
			.param("size", "20"))
			.andExpect(jsonPath("$.content.length()").value(INVOICES))
			.andExpect(jsonPath("$.content[19].customerName").value("取引先0"))
			.andExpect(jsonPath("$.content[19].allocations.length()").value(2)));

		// 1本で読むので、請求の1ページ（取引先を結合）・全件数・消し込み
		assertThat(one).isEqualTo(3);
		assertThat(twenty).isEqualTo(3);
	}

	@Test
	void 入金済みを含む複数の状態の検索のSQLの数は1ページの件数によらず3本() throws Throwable {
		// 請求はどれも一部入金なので、20 件とも当たる（取引先は請求ごとに別）
		long one = SQLの数(() -> mvc.perform(get("/invoices?status=PARTIALLY_PAID,PAID").param("size", "1"))
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.page.totalElements").value(INVOICES)));
		long twenty = SQLの数(() -> mvc.perform(get("/invoices?status=PARTIALLY_PAID,PAID").param("size", "20"))
			.andExpect(jsonPath("$.content.length()").value(INVOICES))
			.andExpect(jsonPath("$.content[19].customerName").value("取引先19"))
			.andExpect(jsonPath("$.content[19].allocations.length()").value(2)));

		// ID を先に選ばず、請求の1ページ（取引先を結合）・全件数・消し込み
		assertThat(one).isEqualTo(3);
		assertThat(twenty).isEqualTo(3);
	}

	@Test
	void 請求の詳細のSQLは取引先を結合して2本() throws Throwable {
		long invoiceId = jdbc.queryForObject("select min(id) from invoice", Long.class);

		long count = SQLの数(() -> mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.customerName").value("取引先0"))
			.andExpect(jsonPath("$.allocations.length()").value(2)));

		// 請求（取引先を結合）と、消し込み（入金を結合）。取引先を後から1件読むと 3 本になる
		assertThat(count).isEqualTo(2);
	}

	@Test
	void 請求ごとに取引先と消し込みと入金を読みに行くとSQLの数が件数に比例して増える() throws Throwable {
		long one = SQLの数(() -> assertThat(perInvoiceFetch.search(NO_CONDITION, 0, 1).getContent()).hasSize(1));
		long twenty = SQLの数(
				() -> assertThat(perInvoiceFetch.search(NO_CONDITION, 0, INVOICES).getContent()).hasSize(INVOICES));

		// 請求の1ページ + 全件数 + 請求ごとに（取引先 + 消し込み + 入金2件）
		assertThat(one).isEqualTo(2 + 1 * 4);
		assertThat(twenty).isEqualTo(2 + INVOICES * 4);
	}

	private long SQLの数(Executable action) throws Throwable {
		statistics.clear();
		action.execute();
		return statistics.getPrepareStatementCount();
	}

}
