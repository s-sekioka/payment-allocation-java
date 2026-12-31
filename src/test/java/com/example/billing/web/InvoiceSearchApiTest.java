package com.example.billing.web;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.Locale;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentAllocationService;
import com.example.billing.payment.PaymentNotificationService;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** 請求の検索（GET /invoices）の条件・並び・ページ・入金の内訳・入力の誤りを、API を通して本物の MySQL で確かめる。 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class InvoiceSearchApiTest {

	/** 日付を見ないテストで使う振込日（今日より前ならどの日でもよい）。 */
	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 1);

	private static final LocalDate NOV_30 = LocalDate.of(2026, 11, 30);

	/** 例: 2026-11-02T01:23:45.123456Z（Instant は UTC の ISO 8601 の文字列で返す）。 */
	private static final String UTC_INSTANT = "\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z";

	/** 例: 2026-11-02（振込日は日付だけを返す）。 */
	private static final String ISO_DATE = "\\d{4}-\\d{2}-\\d{2}";

	@Autowired
	MockMvc mvc;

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

	@BeforeEach
	void clearTables() {
		Tables.clear(jdbc);
	}

	@Test
	void 条件を省くと全件を期日の古い順に同じ期日ならIDの順に返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long dec10 = 請求を作る(customerId, 1_000, LocalDate.of(2026, 12, 10));
		long nov30first = 請求を作る(customerId, 1_000, NOV_30);
		long jan05 = 請求を作る(customerId, 1_000, LocalDate.of(2027, 1, 5));
		long nov30second = 請求を作る(customerId, 1_000, NOV_30);

		mvc.perform(get("/invoices"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(nov30first, nov30second, dec10, jan05)))
			.andExpect(jsonPath("$.page.totalElements").value(4));
	}

	@Test
	void 一覧の1件は取引先の名前と入金の内訳を添えて返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long invoiceId = 請求を作る(customerId, 10_000, NOV_30);
		long manualPaymentId = allocationService.receive(invoiceId, new Yen(3_000), PAID_ON).getPayment().getId();
		// 9,000 円の入金のうち、請求に当てたのは請求残高の 7,000 円まで
		Long notifiedPaymentId = notificationService.receive("example-pay", "evt_1", invoiceId, new Yen(9_000)).paymentId();

		mvc.perform(get("/invoices"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.content[0].id").value(invoiceId))
			.andExpect(jsonPath("$.content[0].customerId").value(customerId))
			.andExpect(jsonPath("$.content[0].customerName").value("株式会社テスト"))
			.andExpect(jsonPath("$.content[0].amount").value(10000))
			.andExpect(jsonPath("$.content[0].balance").value(0))
			.andExpect(jsonPath("$.content[0].dueDate").value("2026-11-30"))
			.andExpect(jsonPath("$.content[0].status").value("PAID"))
			.andExpect(jsonPath("$.content[0].allocations.length()").value(2))
			.andExpect(jsonPath("$.content[0].allocations[0].paymentId").value(manualPaymentId))
			.andExpect(jsonPath("$.content[0].allocations[0].amount").value(3000))
			.andExpect(jsonPath("$.content[0].allocations[0].source").value("MANUAL"))
			.andExpect(jsonPath("$.content[0].allocations[0].paidOn").value("2026-10-01"))
			.andExpect(jsonPath("$.content[0].allocations[0].receivedAt").value(matchesPattern(UTC_INSTANT)))
			.andExpect(jsonPath("$.content[0].allocations[1].paymentId").value(notifiedPaymentId))
			.andExpect(jsonPath("$.content[0].allocations[1].amount").value(7000))
			.andExpect(jsonPath("$.content[0].allocations[1].source").value("NOTIFICATION"))
			.andExpect(jsonPath("$.content[0].allocations[1].paidOn").value(matchesPattern(ISO_DATE)))
			.andExpect(jsonPath("$.content[0].allocations[1].receivedAt").value(matchesPattern(UTC_INSTANT)));
	}

	@Test
	void 入金の無い請求の内訳は空で返し別の請求の入金は混ぜない() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long unpaid = 請求を作る(customerId, 10_000, NOV_30);
		long paid = 請求を作る(customerId, 10_000, LocalDate.of(2026, 12, 1));
		allocationService.receive(paid, new Yen(4_000), PAID_ON);

		mvc.perform(get("/invoices"))
			.andExpect(jsonPath("$.content[0].id").value(unpaid))
			.andExpect(jsonPath("$.content[0].status").value("UNPAID"))
			.andExpect(jsonPath("$.content[0].balance").value(10000))
			.andExpect(jsonPath("$.content[0].allocations.length()").value(0))
			.andExpect(jsonPath("$.content[1].id").value(paid))
			.andExpect(jsonPath("$.content[1].allocations.length()").value(1))
			.andExpect(jsonPath("$.content[1].allocations[0].amount").value(4000));
	}

	@Test
	void 取引先で絞る() throws Exception {
		long a = 取引先を作る("株式会社A");
		long b = 取引先を作る("株式会社B");
		long ofA = 請求を作る(a, 1_000, NOV_30);
		請求を作る(b, 1_000, NOV_30);

		mvc.perform(get("/invoices").param("customerId", String.valueOf(a)))
			.andExpect(jsonPath("$.content[*].id").value(ids(ofA)))
			.andExpect(jsonPath("$.content[0].customerName").value("株式会社A"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "UNPAID&status=PARTIALLY_PAID", "UNPAID,PARTIALLY_PAID" })
	void 状態を複数指定するとどれかに当たる請求を返す(String statuses) throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long unpaid = 請求を作る(customerId, 10_000, NOV_30);
		long partiallyPaid = 請求を作る(customerId, 10_000, NOV_30);
		allocationService.receive(partiallyPaid, new Yen(1_000), PAID_ON);
		long paid = 請求を作る(customerId, 10_000, NOV_30);
		allocationService.receive(paid, new Yen(10_000), PAID_ON);

		mvc.perform(get("/invoices?status=" + statuses))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid, partiallyPaid)));
		// 残高のある状態の片方だけなら、もう片方は混ぜない（残高ありの列では絞らない）
		mvc.perform(get("/invoices").param("status", "UNPAID"))
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid)));
		mvc.perform(get("/invoices").param("status", "PARTIALLY_PAID"))
			.andExpect(jsonPath("$.content[*].id").value(ids(partiallyPaid)));
		mvc.perform(get("/invoices").param("status", "PAID")).andExpect(jsonPath("$.content[*].id").value(ids(paid)));
	}

	@Test
	void 状態の指定に入金済みを含めると入金済みも返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long unpaid = 請求を作る(customerId, 10_000, NOV_30);
		long partiallyPaid = 請求を作る(customerId, 10_000, NOV_30);
		allocationService.receive(partiallyPaid, new Yen(1_000), PAID_ON);
		long paid = 請求を作る(customerId, 10_000, NOV_30);
		allocationService.receive(paid, new Yen(10_000), PAID_ON);

		// 残高のある状態がそろっていても、入金済みも頼まれているので、残高ありの列では絞らない
		mvc.perform(get("/invoices?status=UNPAID,PARTIALLY_PAID,PAID"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid, partiallyPaid, paid)));
		mvc.perform(get("/invoices?status=UNPAID,PAID"))
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid, paid)));
	}

	@Test
	void 期日の範囲は両端を含む() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long before = 請求を作る(customerId, 1_000, LocalDate.of(2026, 11, 29));
		long from = 請求を作る(customerId, 1_000, NOV_30);
		long middle = 請求を作る(customerId, 1_000, LocalDate.of(2026, 12, 15));
		long to = 請求を作る(customerId, 1_000, LocalDate.of(2026, 12, 31));
		long after = 請求を作る(customerId, 1_000, LocalDate.of(2027, 1, 1));

		mvc.perform(get("/invoices").param("dueFrom", "2026-11-30").param("dueTo", "2026-12-31"))
			.andExpect(jsonPath("$.content[*].id").value(ids(from, middle, to)));
		mvc.perform(get("/invoices").param("dueFrom", "2026-12-31"))
			.andExpect(jsonPath("$.content[*].id").value(ids(to, after)));
		mvc.perform(get("/invoices").param("dueTo", "2026-11-30"))
			.andExpect(jsonPath("$.content[*].id").value(ids(before, from)));
	}

	@Test
	void 条件はANDでかかる() throws Exception {
		long a = 取引先を作る("株式会社A");
		long b = 取引先を作る("株式会社B");
		long hit = 請求を作る(a, 10_000, NOV_30);
		long paidOfA = 請求を作る(a, 10_000, NOV_30);
		allocationService.receive(paidOfA, new Yen(10_000), PAID_ON);
		請求を作る(b, 10_000, NOV_30);
		請求を作る(a, 10_000, LocalDate.of(2026, 12, 1));

		mvc.perform(get("/invoices").param("customerId", String.valueOf(a))
			.param("status", "UNPAID")
			.param("dueFrom", "2026-11-01")
			.param("dueTo", "2026-11-30")).andExpect(jsonPath("$.content[*].id").value(ids(hit)));
	}

	@Test
	void 当たる請求が無ければ空の一覧と全件数0を返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		請求を作る(customerId, 1_000, NOV_30);

		mvc.perform(get("/invoices").param("customerId", String.valueOf(customerId + 1)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(0))
			.andExpect(jsonPath("$.page.totalElements").value(0))
			.andExpect(jsonPath("$.page.totalPages").value(0));
	}

	@Test
	void 期日の始まりが終わりより後なら400で項目名と理由を返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		請求を作る(customerId, 1_000, NOV_30);

		mvc.perform(get("/invoices").param("dueFrom", "2026-12-01").param("dueTo", "2026-11-30"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Invalid request content."))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("dueFrom"))
			.andExpect(jsonPath("$.errors[0].reason").value("NotAfterDueTo"));
	}

	@Test
	void 期日の始まりと終わりが同じ日なら誤りにせずその日の請求を返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long nov30 = 請求を作る(customerId, 1_000, NOV_30);
		請求を作る(customerId, 1_000, NOV_30.plusDays(1));

		mvc.perform(get("/invoices").param("dueFrom", "2026-11-30").param("dueTo", "2026-11-30"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(nov30)));
	}

	@ParameterizedTest
	@CsvSource({ "dueFrom, 0999-12-31", "dueFrom, -0001-01-01", "dueTo, +10000-01-01", "dueTo, +999999999-12-31" })
	void 期日が業務の日付の範囲の外なら400で項目名と理由を返す(String field, String value) throws Exception {
		mvc.perform(get("/invoices").param(field, value))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Invalid request content."))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value(field))
			.andExpect(jsonPath("$.errors[0].reason").value("BusinessDateRange"));
	}

	@Test
	void 期日が業務の日付の範囲の両端ちょうどなら受けてその期日の請求を返す() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long minDate = 請求を作る(customerId, 1_000, LocalDate.of(1000, 1, 1));
		long maxDate = 請求を作る(customerId, 1_000, LocalDate.of(9999, 12, 31));

		mvc.perform(get("/invoices").param("dueFrom", "1000-01-01").param("dueTo", "9999-12-31"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(minDate, maxDate)));
	}

	@Test
	void 期日の範囲の外と逆の範囲が重なると誤りは2件でどちらも項目はdueFrom() throws Exception {
		mvc.perform(get("/invoices").param("dueFrom", "+10000-01-01").param("dueTo", "2026-01-01"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Invalid request content."))
			.andExpect(jsonPath("$.errors.length()").value(2))
			.andExpect(jsonPath("$.errors[*].field").value(containsInAnyOrder("dueFrom", "dueFrom")))
			.andExpect(jsonPath("$.errors[*].reason").value(containsInAnyOrder("BusinessDateRange", "NotAfterDueTo")));
	}

	@Test
	void 状態の空の要素は無視する() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long unpaid = 請求を作る(customerId, 10_000, NOV_30);
		long paid = 請求を作る(customerId, 10_000, NOV_30);
		allocationService.receive(paid, new Yen(10_000), PAID_ON);

		mvc.perform(get("/invoices?status=UNPAID,"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid)));
		// 空の要素だけなら、状態で絞らないのと同じ
		mvc.perform(get("/invoices?status=,"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid, paid)));
	}

	@Test
	void pageとsizeで区切りページの情報を添える() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long[] invoiceIds = new long[5];
		for (int i = 0; i < invoiceIds.length; i++) {
			invoiceIds[i] = 請求を作る(customerId, 1_000, NOV_30.plusDays(i));
		}

		mvc.perform(get("/invoices").param("page", "1").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(invoiceIds[2], invoiceIds[3])))
			.andExpect(jsonPath("$.page.number").value(1))
			.andExpect(jsonPath("$.page.size").value(2))
			.andExpect(jsonPath("$.page.totalElements").value(5))
			.andExpect(jsonPath("$.page.totalPages").value(3));
		mvc.perform(get("/invoices").param("page", "2").param("size", "2"))
			.andExpect(jsonPath("$.content[*].id").value(ids(invoiceIds[4])));
	}

	@ParameterizedTest
	@ValueSource(strings = { "status=UNPAID,PAID", "status=UNPAID&customerId=%d" })
	void IDを先に選ばず1本で読む検索も期日とIDの順に区切りページの情報を添える(String condition) throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long dec1 = 請求を作る(customerId, 1_000, LocalDate.of(2026, 12, 1));
		long nov30first = 請求を作る(customerId, 1_000, NOV_30);
		long nov29 = 請求を作る(customerId, 1_000, NOV_30.minusDays(1));
		long nov30second = 請求を作る(customerId, 1_000, NOV_30);
		long nov30third = 請求を作る(customerId, 1_000, NOV_30);
		// 一部入金の請求は条件に当たらないので、ページにも全件数にも入らない
		long partiallyPaid = 請求を作る(customerId, 1_000, NOV_30);
		allocationService.receive(partiallyPaid, new Yen(1), PAID_ON);
		String url = "/invoices?" + condition.formatted(customerId);

		mvc.perform(get(url).param("page", "0").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(nov29, nov30first)));
		mvc.perform(get(url).param("page", "1").param("size", "2"))
			.andExpect(jsonPath("$.content[*].id").value(ids(nov30second, nov30third)))
			.andExpect(jsonPath("$.page.number").value(1))
			.andExpect(jsonPath("$.page.size").value(2))
			.andExpect(jsonPath("$.page.totalElements").value(5))
			.andExpect(jsonPath("$.page.totalPages").value(3));
		mvc.perform(get(url).param("page", "2").param("size", "2"))
			.andExpect(jsonPath("$.content[*].id").value(ids(dec1)))
			.andExpect(jsonPath("$.page.totalElements").value(5));
	}

	@Test
	void pageとsizeを省くと0ページ目を20件で区切る() throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		for (int i = 0; i < 21; i++) {
			請求を作る(customerId, 1_000, NOV_30);
		}

		mvc.perform(get("/invoices"))
			.andExpect(jsonPath("$.content.length()").value(20))
			.andExpect(jsonPath("$.page.number").value(0))
			.andExpect(jsonPath("$.page.size").value(20))
			.andExpect(jsonPath("$.page.totalElements").value(21));
	}

	@Test
	void sizeは100までとpageは読み飛ばす件数がintに収まるところまで受ける() throws Exception {
		mvc.perform(get("/invoices").param("size", "100")).andExpect(status().isOk());
		mvc.perform(get("/invoices").param("page", String.valueOf(PageQuery.MAX_PAGE)).param("size", "100"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(0));
	}

	@ParameterizedTest
	@ValueSource(strings = { "status", "customerId", "dueFrom", "dueTo", "page", "size" })
	void 値の無い項目は省いたのと同じに扱う(String field) throws Exception {
		long customerId = 取引先を作る("株式会社テスト");
		long invoiceId = 請求を作る(customerId, 1_000, NOV_30);

		mvc.perform(get("/invoices").param(field, ""))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(invoiceId)))
			.andExpect(jsonPath("$.page.size").value(20));
	}

	@ParameterizedTest
	@CsvSource({ "size, 101, Max", "size, 0, Positive", "size, abc, InvalidFormat", "page, -1, PositiveOrZero",
			"page, 21474837, Max", "customerId, 0, Positive", "customerId, x, InvalidFormat",
			"status, UNKNOWN, InvalidFormat", "dueFrom, 2026-13-01, InvalidFormat", "dueFrom, 2026/12/01, InvalidFormat", "dueTo, 2026/12/01, InvalidFormat",
			"dueFrom, 2026-11-29T15:00:00.000Z, InvalidFormat", "dueFrom, 2026-11-30T00:00:00, InvalidFormat",
			"dueTo, 2026-11-29T15:00:00.000Z, InvalidFormat", "dueTo, 2026-11-30T00:00:00, InvalidFormat" })
	void 条件やページの指定が誤っていると400で項目名と理由を返す(String field, String value, String reason)
			throws Exception {
		// 日本語のロケールでは短い日付の形 y/MM/dd で / の日付を読めてしまうので、ISO の指定が抜けたら赤にする
		mvc.perform(get("/invoices").locale(Locale.JAPAN).param(field, value))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Invalid request content."))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value(field))
			.andExpect(jsonPath("$.errors[0].reason").value(reason));
	}

	/** jsonPath の {@code [*]} の結果が、この ID だけをこの順に並べたものか（JSON の小さい数は Integer で読まれる）。 */
	private static Matcher<Iterable<? extends Integer>> ids(long... ids) {
		return contains(Arrays.stream(ids).mapToObj(Math::toIntExact).toArray(Integer[]::new));
	}

	private long 取引先を作る(String name) {
		return customers.save(new Customer(name)).getId();
	}

	private long 請求を作る(long customerId, long amount, LocalDate dueDate) {
		return invoiceService.create(customerId, new Yen(amount), dueDate).getId();
	}

}
