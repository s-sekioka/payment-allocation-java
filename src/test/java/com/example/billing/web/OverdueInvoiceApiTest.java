package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import com.example.billing.MutableClock;
import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.example.billing.payment.PaymentAllocationService;
import com.jayway.jsonpath.JsonPath;
import org.hamcrest.Matcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 延滞の一覧（GET /invoices/overdue）。期日の翌日から・残高のある請求すべて・「今日」は日本の日付、を API を通して確かめる。
 * 「今」はテストの時計（{@link MutableClock}）で決める。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, MutableClock.Config.class })
class OverdueInvoiceApiTest {

	/** 日本の 2026-11-02 の 12:00。この時点の「今日」は 11-02。 */
	private static final Instant NOV_2_NOON_JST = Instant.parse("2026-11-02T03:00:00Z");

	private static final LocalDate NOV_2 = LocalDate.of(2026, 11, 2);

	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 15);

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

	long customerId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		clock.set(NOV_2_NOON_JST);
		customerId = customers.save(new Customer("株式会社テスト")).getId();
	}

	@Test
	void 期日の翌日から延滞に入れ期日の当日と期日の前は入れない() throws Exception {
		long yesterday = 請求を作る(10_000, NOV_2.minusDays(1));
		請求を作る(10_000, NOV_2);
		請求を作る(10_000, NOV_2.plusDays(1));

		mvc.perform(get("/invoices/overdue"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(yesterday)))
			.andExpect(jsonPath("$.content[0].daysOverdue").value(1))
			.andExpect(jsonPath("$.page.totalElements").value(1));
	}

	@Test
	void 残高のある請求は未入金も一部入金も入れ入金済みは入れない() throws Exception {
		LocalDate oct1 = LocalDate.of(2026, 10, 1);
		long unpaid = 請求を作る(10_000, oct1);
		long partiallyPaid = 請求を作る(10_000, oct1);
		allocationService.receive(partiallyPaid, new Yen(3_000), PAID_ON);
		long paid = 請求を作る(10_000, oct1);
		allocationService.receive(paid, new Yen(10_000), PAID_ON);

		mvc.perform(get("/invoices/overdue"))
			.andExpect(jsonPath("$.content[*].id").value(ids(unpaid, partiallyPaid)))
			.andExpect(jsonPath("$.content[0].status").value("UNPAID"))
			.andExpect(jsonPath("$.content[0].balance").value(10000))
			.andExpect(jsonPath("$.content[1].status").value("PARTIALLY_PAID"))
			.andExpect(jsonPath("$.content[1].balance").value(7000));
	}

	@Test
	void 残高が1円でも残っていれば延滞に入れる() throws Exception {
		// 残高があるかは MySQL の列（V6 の has_balance）が決めるので、境目を DB を通して確かめる
		long invoiceId = 請求を作る(10_000, LocalDate.of(2026, 10, 1));
		allocationService.receive(invoiceId, new Yen(9_999), PAID_ON);

		mvc.perform(get("/invoices/overdue"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(invoiceId)))
			.andExpect(jsonPath("$.content[0].balance").value(1));
	}

	@Test
	void 今日は日本の日付で数え日本の0時の前はまだ期日の当日() throws Exception {
		long dueNov1 = 請求を作る(10_000, LocalDate.of(2026, 11, 1));
		// 日本の 11-01 23:59:59.999999（UTC でも 11-01）
		clock.set(Instant.parse("2026-11-01T14:59:59.999999Z"));

		mvc.perform(get("/invoices/overdue")).andExpect(jsonPath("$.content.length()").value(0));

		// 日本の 11-02 0:00（UTC ではまだ 11-01 の 15:00）。日本の日付なら期日の翌日なので延滞
		clock.set(Instant.parse("2026-11-01T15:00:00Z"));

		mvc.perform(get("/invoices/overdue"))
			.andExpect(jsonPath("$.content[*].id").value(ids(dueNov1)))
			.andExpect(jsonPath("$.content[0].daysOverdue").value(1));
	}

	@Test
	void 期日の古い順で同じ期日ならIDの順に並べ何日過ぎたかを添える() throws Exception {
		long oct20first = 請求を作る(1_000, LocalDate.of(2026, 10, 20));
		long oct1 = 請求を作る(1_000, LocalDate.of(2026, 10, 1));
		long oct25 = 請求を作る(1_000, LocalDate.of(2026, 10, 25));
		long oct20second = 請求を作る(1_000, LocalDate.of(2026, 10, 20));

		mvc.perform(get("/invoices/overdue"))
			.andExpect(jsonPath("$.content[*].id").value(ids(oct1, oct20first, oct20second, oct25)))
			.andExpect(jsonPath("$.content[*].daysOverdue").value(contains(32, 13, 13, 8)));
	}

	@Test
	void 一覧の1件は検索の1件と同じ中身に何日過ぎたかを足したもの() throws Exception {
		long invoiceId = 請求を作る(10_000, LocalDate.of(2026, 10, 31));
		allocationService.receive(invoiceId, new Yen(4_000), PAID_ON);

		String overdue = mvc.perform(get("/invoices/overdue"))
			.andExpect(jsonPath("$.content[0].customerName").value("株式会社テスト"))
			.andExpect(jsonPath("$.content[0].dueDate").value("2026-10-31"))
			.andExpect(jsonPath("$.content[0].allocations[0].amount").value(4000))
			.andExpect(jsonPath("$.content[0].allocations[0].paidOn").value("2026-10-15"))
			.andExpect(jsonPath("$.content[0].daysOverdue").value(2))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String search = mvc.perform(get("/invoices")).andReturn().getResponse().getContentAsString();

		Map<String, Object> overdueItem = new LinkedHashMap<>(JsonPath.read(overdue, "$.content[0]"));
		assertThat(overdueItem.remove("daysOverdue")).isEqualTo(2);
		assertThat(overdueItem).isEqualTo(JsonPath.read(search, "$.content[0]"));
	}

	@Test
	void pageとsizeで区切りページの情報を添える() throws Exception {
		long[] invoiceIds = new long[5];
		for (int i = 0; i < invoiceIds.length; i++) {
			invoiceIds[i] = 請求を作る(1_000, LocalDate.of(2026, 10, 1).plusDays(i));
		}

		mvc.perform(get("/invoices/overdue").param("page", "1").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(invoiceIds[2], invoiceIds[3])))
			.andExpect(jsonPath("$.page.number").value(1))
			.andExpect(jsonPath("$.page.size").value(2))
			.andExpect(jsonPath("$.page.totalElements").value(5))
			.andExpect(jsonPath("$.page.totalPages").value(3));
		mvc.perform(get("/invoices/overdue"))
			.andExpect(jsonPath("$.content.length()").value(5))
			.andExpect(jsonPath("$.page.size").value(20));
	}

	@Test
	void 取引先で絞るとその取引先の延滞の請求だけを返し省くと全取引先を返す() throws Exception {
		long other = customers.save(new Customer("株式会社ほか")).getId();
		LocalDate oct1 = LocalDate.of(2026, 10, 1);
		long ours = 請求を作る(10_000, oct1);
		long oursLater = 請求を作る(10_000, oct1.plusDays(1));
		long theirs = invoiceService.create(other, new Yen(10_000), oct1).getId();
		// 延滞の決まり（期日の翌日から・残高のある請求）は、取引先で絞っても同じ
		請求を作る(10_000, NOV_2);
		long paid = 請求を作る(10_000, oct1);
		allocationService.receive(paid, new Yen(10_000), PAID_ON);

		mvc.perform(get("/invoices/overdue").param("customerId", String.valueOf(customerId)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content[*].id").value(ids(ours, oursLater)))
			.andExpect(jsonPath("$.content[0].customerName").value("株式会社テスト"))
			.andExpect(jsonPath("$.content[0].daysOverdue").value(32))
			.andExpect(jsonPath("$.page.totalElements").value(2));
		mvc.perform(get("/invoices/overdue").param("customerId", String.valueOf(other)))
			.andExpect(jsonPath("$.content[*].id").value(ids(theirs)));
		mvc.perform(get("/invoices/overdue")).andExpect(jsonPath("$.content[*].id").value(ids(ours, theirs, oursLater)));
		// 値の無い customerId は、検索と同じく省いたのと同じ
		mvc.perform(get("/invoices/overdue").param("customerId", ""))
			.andExpect(jsonPath("$.content[*].id").value(ids(ours, theirs, oursLater)));
	}

	@Test
	void 無い取引先で絞ると空の一覧を返す() throws Exception {
		請求を作る(10_000, LocalDate.of(2026, 10, 1));

		mvc.perform(get("/invoices/overdue").param("customerId", String.valueOf(customerId + 1)))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(0))
			.andExpect(jsonPath("$.page.totalElements").value(0));
	}

	@Test
	void 延滞の請求が無ければ空の一覧を返す() throws Exception {
		請求を作る(1_000, NOV_2);

		mvc.perform(get("/invoices/overdue"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(0))
			.andExpect(jsonPath("$.page.totalElements").value(0));
	}

	@ParameterizedTest
	@CsvSource({ "size, 101, Max", "size, 0, Positive", "page, -1, PositiveOrZero", "page, x, InvalidFormat",
			"customerId, 0, Positive", "customerId, -1, Positive", "customerId, x, InvalidFormat" })
	void 取引先やページの指定が誤っていると400で項目名と理由を返す(String field, String value, String reason)
			throws Exception {
		mvc.perform(get("/invoices/overdue").param(field, value))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value(field))
			.andExpect(jsonPath("$.errors[0].reason").value(reason));
	}

	/** jsonPath の {@code [*]} の結果が、この ID だけをこの順に並べたものか（JSON の小さい数は Integer で読まれる）。 */
	private static Matcher<Iterable<? extends Integer>> ids(long... ids) {
		return contains(Arrays.stream(ids).mapToObj(Math::toIntExact).toArray(Integer[]::new));
	}

	private long 請求を作る(long amount, LocalDate dueDate) {
		return invoiceService.create(customerId, new Yen(amount), dueDate).getId();
	}

}
