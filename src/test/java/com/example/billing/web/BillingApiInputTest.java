package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** 入力の誤りを、DB に何も残さずに 400／415 の ProblemDetail で返すことを確かめる。 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class BillingApiInputTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	long customerId;

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@ParameterizedTest
	@ValueSource(strings = { "{\"amount\": -1, \"paidOn\": \"2026-10-01\"}", "{}",
			"{\"amount\": 99999999999999999999, \"paidOn\": \"2026-10-01\"}", "{\"amount\": " })
	void 金額が負やnullやlongを超える値やJSONが壊れていると400で何も残らない(String body) throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content(body))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

		assertThat(count("payment")).isZero();
	}

	@Test
	void 検証に落ちた400は悪い項目の名前と理由を返す() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 0, "paidOn": "2026-10-01"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("amount"))
			.andExpect(jsonPath("$.errors[0].reason").value("Positive"));
	}

	@Test
	void 入金の金額が小数なら400で項目名を返し何も残らない() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1.5, "paidOn": "2026-10-01"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors[0].field").value("amount"))
			.andExpect(jsonPath("$.errors[0].reason").value("InvalidFormat"));

		assertThat(count("payment")).isZero();
	}

	@Test
	void 金額が文字列なら400で何も残らない() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": "5", "paidOn": "2026-10-01"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("amount"));

		assertThat(count("payment")).isZero();
	}

	@Test
	void キーが重なると400で何も残らない() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1, "amount": 7, "paidOn": "2026-10-01"}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

		assertThat(count("payment")).isZero();
	}

	@Test
	void 知らない項目は無視して受ける() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1000, "paidOn": "2026-10-01", "memo": "知らない項目"}
				"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.amount").value(1000));
	}

	@Test
	void ContentTypeがJSONでないと415() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.TEXT_PLAIN).content("1000"))
			.andExpect(status().isUnsupportedMediaType())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));

		assertThat(count("payment")).isZero();
	}

	@ParameterizedTest
	@CsvSource({ "GET, /invoices/{id}, invoiceId", "POST, /invoices/{id}/payments, invoiceId",
			"POST, /payment-notifications/{id}/accept, id", "POST, /payment-notifications/{id}/reject, id" })
	void パスのIDが数値でないと400で項目名と理由を返し送った値は応答に映さない(String method, String path, String field)
			throws Exception {
		// 送った値が応答に出ないことを確かめるので、ほかの文字列と紛れない値にする
		String notANumber = "abcXyz987";
		String response = mvc
			.perform(request(HttpMethod.valueOf(method), path, notANumber).contentType(MediaType.APPLICATION_JSON)
				.content("""
						{"amount": 1000, "paidOn": "2026-10-01", "invoiceId": %d}
						""".formatted(invoiceId)))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail").value("Invalid request content."))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value(field))
			.andExpect(jsonPath("$.errors[0].reason").value("InvalidFormat"))
			.andReturn()
			.getResponse()
			.getContentAsString();

		// instance は要求のパス（Spring がどの ProblemDetail にも付ける）なので、そこだけは送った値を含む
		Map<String, Object> problem = new LinkedHashMap<>(JsonPath.read(response, "$"));
		problem.remove("instance");
		assertThat(problem.toString()).doesNotContain(notANumber);
		assertThat(count("payment")).isZero();
	}

	@Test
	void 取引先の名前は100文字なら作れる() throws Exception {
		mvc.perform(post("/customers").contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "%s"}
				""".formatted("あ".repeat(100))))
			.andExpect(status().isCreated());
	}

	@Test
	void 取引先の名前が101文字なら400で項目名を返す() throws Exception {
		mvc.perform(post("/customers").contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "%s"}
				""".formatted("あ".repeat(101))))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("name"))
			.andExpect(jsonPath("$.errors[0].reason").value("Size"));
	}

	@Test
	void 請求の金額が0なら400() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 0, "dueDate": "2026-11-30"}
				""".formatted(customerId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("amount"));
	}

	@Test
	void 請求は期日が過去でも作れる() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "2000-01-01"}
				""".formatted(customerId)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.dueDate").value("2000-01-01"));
	}

	@ParameterizedTest
	@ValueSource(strings = { "0000-06-01", "0999-12-31" })
	void 請求の期日が1000年1月1日より前なら400で項目名と理由を返し請求は作られない(String dueDate) throws Exception {
		// MySQL の DATE が保証する範囲の下限（技術の下限）。年 0 以前は、DB に別の年が入って延滞の日数が大きくずれた
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "%s"}
				""".formatted(customerId, dueDate)))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("dueDate"))
			.andExpect(jsonPath("$.errors[0].reason").value("Min"));

		assertThat(count("invoice")).isEqualTo(1);
	}

	@ParameterizedTest
	@ValueSource(strings = { "2026-12-29T15:00:00.000Z", "2026-12-30T00:00:00" })
	void 請求の期日が時刻つきなら時刻を捨てずに400で項目名と理由を返し請求は作られない(String dueDate) throws Exception {
		// 1 つ目は、日本の 12-30 の 0:00 を JavaScript の Date のまま送った形。時刻と Z を捨てて受けると、期日が 1 日前の 12-29 になる
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "%s"}
				""".formatted(customerId, dueDate)))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("dueDate"))
			.andExpect(jsonPath("$.errors[0].reason").value("InvalidFormat"));

		assertThat(count("invoice")).isEqualTo(1);
	}

	@Test
	void 請求の期日が1000年1月1日なら作れてDBにも同じ日付が入る() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "1000-01-01"}
				""".formatted(customerId)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.dueDate").value("1000-01-01"));

		assertThat(jdbc.queryForObject("select cast(min(due_date) as char) from invoice", String.class))
			.isEqualTo("1000-01-01");
	}

	@Test
	void 請求の期日が9999年12月31日より後なら400で項目名と理由を返し請求は作られない() throws Exception {
		// 上限は MySQL の DATE が保証する範囲の上限（技術の上限）。年が 5 桁になる日付は "+" 付きで送る
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "+10000-01-01"}
				""".formatted(customerId)))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("dueDate"))
			.andExpect(jsonPath("$.errors[0].reason").value("Max"));

		assertThat(count("invoice")).isEqualTo(1);
	}

	@Test
	void 請求の期日が9999年12月31日なら作れてDBにも同じ日付が入る() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "9999-12-31"}
				""".formatted(customerId)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.dueDate").value("9999-12-31"));

		assertThat(jdbc.queryForObject("select cast(max(due_date) as char) from invoice", String.class))
			.isEqualTo("9999-12-31");
	}

	@ParameterizedTest
	@CsvSource({ "0999-12-31, Min", "+10000-01-01, Max" })
	void 無い取引先に範囲外の期日で請求を作ると404でなく400を返す(String dueDate, String reason) throws Exception {
		// 期日の範囲は取引先を探す前に確かめる（振込日と同じ順。金額 0 などの入力の誤りと同じく、取引先があるかより先に 400）
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": 999999, "amount": 100, "dueDate": "%s"}
				""".formatted(dueDate)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors.length()").value(1))
			.andExpect(jsonPath("$.errors[0].field").value("dueDate"))
			.andExpect(jsonPath("$.errors[0].reason").value(reason));

		assertThat(count("invoice")).isEqualTo(1);
	}

	@Test
	void 請求の取引先のIDが小数なら400で請求は作られない() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d.5, "amount": 100, "dueDate": "2026-11-30"}
				""".formatted(customerId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("customerId"));

		assertThat(count("invoice")).isEqualTo(1);
	}

	@Test
	void 請求の金額が小数なら400で請求は作られない() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100.9, "dueDate": "2026-11-30"}
				""".formatted(customerId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("amount"));

		assertThat(count("invoice")).isEqualTo(1);
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

}
