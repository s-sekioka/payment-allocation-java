package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/** API を通して、請求を作り、入金を当て、失敗を ProblemDetail で返すまでを本物の MySQL で確かめる。 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class BillingApiTest {

	@Autowired
	MockMvc mvc;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	void clearTables() {
		Tables.clear(jdbc);
	}

	@Test
	void 請求を作って一部を入金すると残高と状態が変わる() throws Exception {
		long invoiceId = 請求を作る(10_000);

		String payment = mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 3000, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.invoiceId").value(invoiceId))
			.andExpect(jsonPath("$.amount").value(3000))
			.andExpect(jsonPath("$.invoiceBalance").value(7000))
			.andExpect(jsonPath("$.invoiceStatus").value("PARTIALLY_PAID"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		long paymentId = jdbc.queryForObject("select id from payment", Long.class);
		assertThat(((Number) JsonPath.read(payment, "$.paymentId")).longValue()).isEqualTo(paymentId);

		mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.amount").value(10000))
			.andExpect(jsonPath("$.dueDate").value("2026-11-30"))
			.andExpect(jsonPath("$.balance").value(7000))
			.andExpect(jsonPath("$.status").value("PARTIALLY_PAID"));
	}

	@Test
	void 払いすぎは409のProblemDetailで残高を添えて返す() throws Exception {
		long invoiceId = 請求を作る(10_000);

		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 10001, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(409))
			.andExpect(jsonPath("$.balance").value(10000))
			.andExpect(jsonPath("$.requested").value(10001));

		mvc.perform(get("/invoices/{id}", invoiceId)).andExpect(jsonPath("$.balance").value(10000));
	}

	@Test
	void 金額が0の入金は400のProblemDetailで返す() throws Exception {
		long invoiceId = 請求を作る(10_000);

		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 0, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(400));

		assertThat(count("payment")).isZero();
	}

	@Test
	void 請求残高ちょうどを入金すると入金済みになる() throws Exception {
		long invoiceId = 請求を作る(10_000);

		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 10000, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.invoiceBalance").value(0))
			.andExpect(jsonPath("$.invoiceStatus").value("PAID"));
	}

	@Test
	void 入金済みの請求への入金は払いすぎと同じ409で何も残らない() throws Exception {
		long invoiceId = 請求を作る(10_000);
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 10000, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isCreated());

		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 3000, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isConflict())
			.andExpect(jsonPath("$.balance").value(0))
			.andExpect(jsonPath("$.requested").value(3000));

		assertThat(count("payment")).isEqualTo(1);
		assertThat(jdbc.queryForObject("select count(*) from audit_log where result = 'FAILURE'", Long.class))
			.isEqualTo(1);
	}

	@Test
	void 無い請求への入金は監査に残さずWARNのログに出す(CapturedOutput output) throws Exception {
		mvc.perform(post("/invoices/{id}/payments", 999_999).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 1000, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isNotFound());

		assertThat(count("audit_log")).isZero();
		assertThat(output).contains("WARN").contains("請求が見つかりません: 999999");
	}

	@Test
	void 払いすぎはWARNのログに請求のIDと金額と請求残高を出す(CapturedOutput output) throws Exception {
		long invoiceId = 請求を作る(10_000);

		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 10001, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isConflict());

		assertThat(output).contains("払いすぎ: invoiceId=" + invoiceId + " requested=10001 balance=10000");
	}

	@Test
	void 無い請求への入金は404のProblemDetailで返す() throws Exception {
		mvc.perform(post("/invoices/{id}/payments", 999_999).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"amount": 1000, "paidOn": "2026-10-01"}
					"""))
			.andExpect(status().isNotFound())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail", containsString("999999")));
	}

	@Test
	void 無い請求を読むと404のProblemDetailで返す() throws Exception {
		mvc.perform(get("/invoices/{id}", 999_999))
			.andExpect(status().isNotFound())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.detail", containsString("999999")));
	}

	@Test
	void 無い取引先には請求を作れず404で返す() throws Exception {
		mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": 999999, "amount": 10000, "dueDate": "2026-11-30"}
				"""))
			.andExpect(status().isNotFound())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
	}

	@Test
	void 名前が空の取引先は400のProblemDetailで返す() throws Exception {
		mvc.perform(post("/customers").contentType(MediaType.APPLICATION_JSON).content("""
				{"name": " "}
				"""))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	private long 請求を作る(long amount) throws Exception {
		String customer = mvc.perform(post("/customers").contentType(MediaType.APPLICATION_JSON).content("""
				{"name": "株式会社テスト"}
				"""))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.name").value("株式会社テスト"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		long customerId = ((Number) JsonPath.read(customer, "$.id")).longValue();

		String invoice = mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": %d, "dueDate": "2026-11-30"}
				""".formatted(customerId, amount)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.customerId").value(customerId))
			.andExpect(jsonPath("$.status").value("UNPAID"))
			.andReturn()
			.getResponse()
			.getContentAsString();
		return ((Number) JsonPath.read(invoice, "$.id")).longValue();
	}

}
