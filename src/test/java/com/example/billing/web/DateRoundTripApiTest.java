package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 日付の往復。期日と振込日が、送った日付・応答・DB の生の値・読み直した値でずれないことを確かめる。
 * 1582-10-05〜14 は、Java の古い日付型（java.sql.Date）を通ると DB の生の値が送った日付とずれる日付で、
 * Hibernate に JDBC 4.2 の日付の受け渡しを使わせる設定（application.properties の java_time_use_direct_jdbc）が効いていないと赤になる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DateRoundTripApiTest {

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
	@ValueSource(strings = { "1000-01-01", "1582-10-04", "1582-10-05", "1582-10-14", "1582-10-15", "9999-12-31" })
	void 請求の期日は応答にもDBの生の値にも読み直した値にも送った日付のまま入る(String dueDate) throws Exception {
		String created = mvc.perform(post("/invoices").contentType(MediaType.APPLICATION_JSON).content("""
				{"customerId": %d, "amount": 100, "dueDate": "%s"}
				""".formatted(customerId, dueDate)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.dueDate").value(dueDate))
			.andReturn()
			.getResponse()
			.getContentAsString();
		int createdId = JsonPath.read(created, "$.id");

		assertThat(jdbc.queryForObject("select cast(due_date as char) from invoice where id = ?", String.class,
				createdId))
			.isEqualTo(dueDate);
		mvc.perform(get("/invoices/{id}", createdId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.dueDate").value(dueDate));
	}

	@ParameterizedTest
	@ValueSource(strings = { "1000-01-01", "1582-10-04", "1582-10-05", "1582-10-14", "1582-10-15" })
	void 振込日は応答にもDBの生の値にも読み直した値にも送った日付のまま入る(String paidOn) throws Exception {
		// 振込日は未来を断るので、上の端（9999-12-31）は期日だけで確かめる
		mvc.perform(post("/invoices/{id}/payments", invoiceId).contentType(MediaType.APPLICATION_JSON).content("""
				{"amount": 1000, "paidOn": "%s"}
				""".formatted(paidOn)))
			.andExpect(status().isCreated())
			.andExpect(jsonPath("$.paidOn").value(paidOn));

		assertThat(jdbc.queryForObject("select cast(paid_on as char) from payment", String.class)).isEqualTo(paidOn);
		mvc.perform(get("/invoices/{id}", invoiceId))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.allocations[0].paidOn").value(paidOn));
	}

}
