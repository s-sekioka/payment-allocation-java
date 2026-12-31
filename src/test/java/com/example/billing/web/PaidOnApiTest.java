package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;

import com.example.billing.MutableClock;
import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 振込日。手で記録する入金は必ず受けて未来の日付だけを 400 にし、通知から作る入金は通知を受けた日（日本の日付）にする。
 * 請求の詳細と検索の入金の内訳に出す。「今」はテストの時計（{@link MutableClock}）で決める。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, MutableClock.Config.class })
class PaidOnApiTest {

	/** 日本の 2026-11-02 の 12:00。この時点の「今日」は 11-02。 */
	private static final Instant NOV_2_NOON_JST = Instant.parse("2026-11-02T03:00:00Z");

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

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		clock.set(NOV_2_NOON_JST);
		long customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@Test
	void 振込日が無いと400で項目名と理由を返し何も残らない() throws Exception {
		pay("""
				{"amount": 1000}
				""")
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("paidOn"))
			.andExpect(jsonPath("$.errors[0].reason").value("NotNull"));

		assertThat(count("payment")).isZero();
	}

	@Test
	void 振込日が明日なら400で項目名と理由を返し入金も監査も残らず残高も変わらない() throws Exception {
		pay(1_000, "2026-11-03").andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("paidOn"))
			.andExpect(jsonPath("$.errors[0].reason").value("PastOrPresent"));

		assertThat(count("payment")).isZero();
		assertThat(count("allocation")).isZero();
		assertThat(count("audit_log")).isZero();
		mvc.perform(get("/invoices/{id}", invoiceId)).andExpect(jsonPath("$.balance").value(10000));
	}

	@Test
	void 振込日が今日なら受けて応答に振込日を返す() throws Exception {
		pay(1_000, "2026-11-02").andExpect(status().isCreated()).andExpect(jsonPath("$.paidOn").value("2026-11-02"));
	}

	@Test
	void 振込日が請求を作る前の日付でも前払いとして受ける() throws Exception {
		pay(1_000, "2025-01-15").andExpect(status().isCreated()).andExpect(jsonPath("$.paidOn").value("2025-01-15"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "0000-01-01", "0999-12-31" })
	void 振込日が1000年1月1日より前なら400で項目名と理由を返し何も残らない(String paidOn) throws Exception {
		// MySQL の DATE が保証する範囲の下限（技術の下限）。これより前は、応答と DB で別の日付になりうる
		pay(1_000, paidOn).andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("paidOn"))
			.andExpect(jsonPath("$.errors[0].reason").value("Min"));

		assertThat(count("payment")).isZero();
		assertThat(count("audit_log")).isZero();
	}

	@Test
	void 振込日が1000年1月1日なら受けてDBにも同じ日付が入る() throws Exception {
		pay(1_000, "1000-01-01").andExpect(status().isCreated()).andExpect(jsonPath("$.paidOn").value("1000-01-01"));

		assertThat(jdbc.queryForObject("select cast(paid_on as char) from payment", String.class))
			.isEqualTo("1000-01-01");
	}

	@Test
	void 無い請求に未来の振込日で入金すると404でなく400を返す() throws Exception {
		// 振込日は請求を見る前に確かめる（金額 0 などの入力の誤りと同じく、請求があるかより先に 400）
		mvc.perform(post("/invoices/{id}/payments", 999_999).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1000, "paidOn": "2026-11-03"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("paidOn"))
			.andExpect(jsonPath("$.errors[0].reason").value("PastOrPresent"));
		mvc.perform(post("/invoices/{id}/payments", 999_999).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1000, "paidOn": "0999-12-31"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].reason").value("Min"));
		// 振込日が正しければ、今までどおり 404
		mvc.perform(post("/invoices/{id}/payments", 999_999).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1000, "paidOn": "2026-11-02"}
				""")).andExpect(status().isNotFound());
	}

	@Test
	void 入金の受付時刻と監査の時刻は同じ時計から取る() throws Exception {
		// テストの時計（UTC の 2026-11-02T03:00:00Z）。本当の今とは違う
		pay(3_000, "2026-11-02").andExpect(status().isCreated());
		// 払いすぎの失敗の監査（別のトランザクションで書く）も同じ時計
		clock.set(Instant.parse("2026-11-02T04:00:00Z"));
		pay(99_999, "2026-11-02").andExpect(status().isConflict());

		assertThat(jdbc.queryForObject("select cast(received_at as char) from payment", String.class))
			.isEqualTo("2026-11-02 03:00:00.000000");
		assertThat(jdbc.queryForList("select cast(recorded_at as char) from audit_log order by id", String.class))
			.containsExactly("2026-11-02 03:00:00.000000", "2026-11-02 04:00:00.000000");
	}

	@Test
	void 確認待ちの通知を退けた判断の監査の時刻も同じ時計から取る() throws Exception {
		// 無い請求への通知は確認待ちになる（この経路は監査を書かない）。テストの時計は本当の今とは違う
		clock.set(Instant.parse("2026-11-02T05:00:00Z"));
		String pending = notify("evt_1", 999_999).andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		long notificationId = ((Number) JsonPath.read(pending, "$.id")).longValue();
		assertThat(count("audit_log")).isZero();

		clock.set(Instant.parse("2026-11-02T06:00:00Z"));
		mvc.perform(post("/payment-notifications/{id}/reject", notificationId)).andExpect(status().isOk());

		assertThat(jdbc.queryForList("select cast(recorded_at as char) from audit_log order by id", String.class))
			.containsExactly("2026-11-02 06:00:00.000000");
	}

	@Test
	void 今日は日本の日付で数え日本の0時を過ぎたらその日の振込日を受ける() throws Exception {
		// 日本の 11-01 23:59:59.999999。今日は 11-01 なので、11-02 は未来
		clock.set(Instant.parse("2026-11-01T14:59:59.999999Z"));
		pay(1_000, "2026-11-02").andExpect(status().isBadRequest());

		// 日本の 11-02 0:00（UTC ではまだ 11-01）
		clock.set(Instant.parse("2026-11-01T15:00:00Z"));
		pay(1_000, "2026-11-02").andExpect(status().isCreated());
	}

	@Test
	void 振込日の形が誤っていると400で項目名を返す() throws Exception {
		pay("""
				{"amount": 1000, "paidOn": "2026/11/02"}
				""")
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.detail").value("Invalid request content."))
			.andExpect(jsonPath("$.errors[0].field").value("paidOn"))
			.andExpect(jsonPath("$.errors[0].reason").value("InvalidFormat"));

		assertThat(count("payment")).isZero();
	}

	@ParameterizedTest
	@ValueSource(strings = { "2026-11-01T15:00:00.000Z", "2026-11-02T00:00:00" })
	void 振込日が時刻つきなら時刻を捨てずに400で項目名と理由を返し何も残らない(String paidOn) throws Exception {
		// 1 つ目は、日本の 11-02 の 0:00 を JavaScript の Date のまま送った形。時刻と Z を捨てて受けると、振込日が 1 日前の 11-01 になる
		pay(1_000, paidOn).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("paidOn"))
			.andExpect(jsonPath("$.errors[0].reason").value("InvalidFormat"));

		assertThat(count("payment")).isZero();
	}

	@Test
	void 請求の詳細と検索の入金の内訳に振込日を出す() throws Exception {
		pay(3_000, "2026-10-28").andExpect(status().isCreated());

		mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.allocations.length()").value(1))
			.andExpect(jsonPath("$.allocations[0].amount").value(3000))
			.andExpect(jsonPath("$.allocations[0].paidOn").value("2026-10-28"))
			.andExpect(jsonPath("$.allocations[0].receivedAt").value("2026-11-02T03:00:00Z"))
			.andExpect(jsonPath("$.allocations[0].source").value("MANUAL"));
		mvc.perform(get("/invoices")).andExpect(jsonPath("$.content[0].allocations[0].paidOn").value("2026-10-28"));
	}

	@Test
	void 請求の詳細は検索の1件と同じ形で返す() throws Exception {
		pay(3_000, "2026-10-28").andExpect(status().isCreated());

		String detail = mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(jsonPath("$.customerName").value("株式会社テスト"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		String search = mvc.perform(get("/invoices")).andReturn().getResponse().getContentAsString();

		assertThat((Object) JsonPath.read(detail, "$")).isEqualTo(JsonPath.read(search, "$.content[0]"));
	}

	@Test
	void 通知から作る入金の振込日は通知を受けた時刻の日本の日付() throws Exception {
		// 日本の 11-02 0:30（UTC では 11-01）
		clock.set(Instant.parse("2026-11-01T15:30:00Z"));
		notify("evt_1", invoiceId).andExpect(status().isCreated());

		mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(jsonPath("$.allocations[0].source").value("NOTIFICATION"))
			.andExpect(jsonPath("$.allocations[0].paidOn").value("2026-11-02"));
	}

	@Test
	void 確認待ちの通知を後で認めても振込日は認めた日ではなく通知を受けた日() throws Exception {
		// 日本の 11-01 23:00 に、無い請求への通知が届いて確認待ちになる
		clock.set(Instant.parse("2026-11-01T14:00:00Z"));
		String pending = notify("evt_1", 999_999).andExpect(status().isAccepted())
			.andReturn()
			.getResponse()
			.getContentAsString();
		long notificationId = ((Number) JsonPath.read(pending, "$.id")).longValue();

		// 日本の 11-04 12:00 に、担当者が請求を選んで認める
		clock.set(Instant.parse("2026-11-04T03:00:00Z"));
		mvc.perform(post("/payment-notifications/{id}/accept", notificationId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"invoiceId": %d}
					""".formatted(invoiceId))).andExpect(status().isCreated());

		mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(jsonPath("$.allocations[0].paidOn").value("2026-11-01"))
			.andExpect(jsonPath("$.allocations[0].receivedAt").value("2026-11-04T03:00:00Z"));
	}

	private ResultActions pay(long amount, String paidOn) throws Exception {
		return pay("""
				{"amount": %d, "paidOn": "%s"}
				""".formatted(amount, paidOn));
	}

	private ResultActions pay(String body) throws Exception {
		return mvc.perform(
				post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content(body));
	}

	private ResultActions notify(String notificationId, long targetInvoiceId) throws Exception {
		return mvc.perform(post("/payment-notifications").contentType(MediaType.APPLICATION_JSON).content("""
				{"provider": "example-pay", "notificationId": "%s", "invoiceId": %d, "amount": 3000}
				""".formatted(notificationId, targetInvoiceId)));
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

}
