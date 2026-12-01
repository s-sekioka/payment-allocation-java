package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.greaterThan;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/** 決済の通知の受け口と、確認待ちの通知を扱う API を、API を通して本物の MySQL で確かめる。 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class PaymentNotificationApiTest {

	@Autowired
	MockMvc mvc;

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
		long customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@Test
	void 初めての通知は201で入金と当てた額を返す() throws Exception {
		notify("evt_1", invoiceId, 12_000).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PROCESSED"))
			.andExpect(jsonPath("$.paymentId").value(greaterThan(0)))
			.andExpect(jsonPath("$.invoiceId").value(invoiceId))
			.andExpect(jsonPath("$.amount").value(12000))
			.andExpect(jsonPath("$.allocatedAmount").value(10000))
			.andExpect(jsonPath("$.unallocatedAmount").value(2000))
			.andExpect(jsonPath("$.duplicate").value(false));
	}

	@Test
	void まだ当てていない額が出たらWARNのログに出す(CapturedOutput output) throws Exception {
		notify("evt_1", invoiceId, 12_000).andExpect(status().isCreated());

		assertThat(output.getOut()).containsPattern(
				"WARN .*まだ当てていない額があります: paymentId=\\d+ invoiceId=" + invoiceId + " unallocated=2000");
	}

	@Test
	void 請求残高の中に収まればまだ当てていない額のWARNは出さない(CapturedOutput output) throws Exception {
		notify("evt_1", invoiceId, 10_000).andExpect(status().isCreated());

		assertThat(output.getOut()).doesNotContain("まだ当てていない額があります");
	}

	@Test
	void 同じ通知の2回目は200で同じ結果を返す() throws Exception {
		notify("evt_1", invoiceId, 3_000).andExpect(status().isCreated());

		notify("evt_1", invoiceId, 3_000).andExpect(status().isOk())
			.andExpect(jsonPath("$.allocatedAmount").value(3000))
			.andExpect(jsonPath("$.duplicate").value(true));
	}

	@Test
	void 同じ通知のIDで中身が違えば409でWARNのログに中身を出す(CapturedOutput output) throws Exception {
		notify("evt_1", invoiceId, 3_000).andExpect(status().isCreated());

		notify("evt_1", invoiceId, 4_000).andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.status").value(409));

		assertThat(output.getOut()).contains("中身の違う通知を拒みました: provider=example-pay notificationId=evt_1 invoiceId="
				+ invoiceId + " amount=4000");
	}

	@Test
	void 無い請求への通知は202で確認待ちにしてWARNのログに中身を出す(CapturedOutput output) throws Exception {
		notify("evt_1", 999_999, 3_000).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.status").value("PENDING"))
			.andExpect(jsonPath("$.amount").value(3000))
			// 入金が無いので、入金の ID・当てた額・まだ当てていない額は 0 でなく null（項目は残す）
			.andExpect(jsonPath("$.paymentId").value(nullValue()))
			.andExpect(jsonPath("$.allocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.unallocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.duplicate").value(false));

		notify("evt_1", 999_999, 3_000).andExpect(status().isAccepted())
			.andExpect(jsonPath("$.paymentId").value(nullValue()))
			.andExpect(jsonPath("$.allocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.unallocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.duplicate").value(true));

		assertThat(output.getOut()).contains(
				"請求が無い通知を確認待ちにしました: provider=example-pay notificationId=evt_1 invoiceId=999999 amount=3000");
	}

	@Test
	void 確認待ちの通知を一覧で見て認めると201で入金にする() throws Exception {
		notify("evt_1", 999_999, 3_000).andExpect(status().isAccepted());
		String list = mvc.perform(get("/payment-notifications").param("status", "PENDING"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.content[0].notificationId").value("evt_1"))
			.andExpect(jsonPath("$.content[0].invoiceId").value(999999))
			.andExpect(jsonPath("$.content[0].amount").value(3000))
			.andExpect(jsonPath("$.content[0].status").value("PENDING"))
			.andExpect(jsonPath("$.content[0].receivedAt").isNotEmpty())
			.andReturn()
			.getResponse()
			.getContentAsString();
		long id = ((Number) JsonPath.read(list, "$.content[0].id")).longValue();

		accept(id, invoiceId).andExpect(status().isCreated())
			.andExpect(jsonPath("$.status").value("PROCESSED"))
			.andExpect(jsonPath("$.invoiceId").value(invoiceId))
			.andExpect(jsonPath("$.allocatedAmount").value(3000));
		accept(id, invoiceId).andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));

		mvc.perform(get("/payment-notifications").param("status", "PENDING"))
			.andExpect(jsonPath("$.content.length()").value(0));
	}

	@Test
	void 確認待ちの一覧は請求の検索と同じpageとsizeで区切る() throws Exception {
		notify("evt_1", 999_999, 1_000).andExpect(status().isAccepted());
		notify("evt_2", 999_999, 2_000).andExpect(status().isAccepted());
		notify("evt_3", 999_999, 3_000).andExpect(status().isAccepted());

		mvc.perform(get("/payment-notifications").param("status", "PENDING").param("page", "1").param("size", "2"))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.content.length()").value(1))
			.andExpect(jsonPath("$.content[0].notificationId").value("evt_3"))
			.andExpect(jsonPath("$.page.number").value(1))
			.andExpect(jsonPath("$.page.size").value(2))
			.andExpect(jsonPath("$.page.totalElements").value(3))
			.andExpect(jsonPath("$.page.totalPages").value(2));
		mvc.perform(get("/payment-notifications").param("status", "PENDING"))
			.andExpect(jsonPath("$.content.length()").value(3))
			.andExpect(jsonPath("$.page.size").value(20));
	}

	@Test
	void 確認待ちの一覧のsizeが100を超えると400で項目名を返す() throws Exception {
		mvc.perform(get("/payment-notifications").param("status", "PENDING").param("size", "101"))
			.andExpect(status().isBadRequest())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
			.andExpect(jsonPath("$.errors[0].field").value("size"))
			.andExpect(jsonPath("$.errors[0].reason").value("Max"));
	}

	@Test
	void 確認待ちの通知を退けると200で入金にしたものは退けられず退けたものは認められず409() throws Exception {
		long pending = idOf(notify("evt_1", 999_999, 3_000));
		long processed = idOf(notify("evt_2", invoiceId, 3_000));

		mvc.perform(post("/payment-notifications/{id}/reject", pending))
			.andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REJECTED"))
			.andExpect(jsonPath("$.paymentId").value(nullValue()))
			.andExpect(jsonPath("$.allocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.unallocatedAmount").value(nullValue()));
		// 退けた通知の送り直しは、確認待ちではないので 202 でなく 200（重複）
		notify("evt_1", 999_999, 3_000).andExpect(status().isOk())
			.andExpect(jsonPath("$.status").value("REJECTED"))
			.andExpect(jsonPath("$.paymentId").value(nullValue()))
			.andExpect(jsonPath("$.allocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.unallocatedAmount").value(nullValue()))
			.andExpect(jsonPath("$.duplicate").value(true));
		mvc.perform(post("/payment-notifications/{id}/reject", processed))
			.andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		// 退けた通知は、実在する請求でも無い請求でも認められない（状態を先に見るので、無い請求でも 404 でなく 409）
		accept(pending, invoiceId).andExpect(status().isConflict())
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
		accept(pending, 888_888).andExpect(status().isConflict());
	}

	@Test
	void 無い通知を認めると404で無い請求で認めると404() throws Exception {
		long pending = idOf(notify("evt_1", 999_999, 3_000));

		accept(777_777, invoiceId).andExpect(status().isNotFound());
		accept(pending, 888_888).andExpect(status().isNotFound());
	}

	@Test
	void 通知のIDが無ければ400で項目名を返す() throws Exception {
		mvc.perform(post("/payment-notifications").contentType(MediaType.APPLICATION_JSON).content("""
				{"provider": "example-pay", "invoiceId": %d, "amount": 3000}
				""".formatted(invoiceId)))
			.andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("notificationId"))
			.andExpect(jsonPath("$.errors[0].reason").value("NotBlank"));
	}

	@Test
	void 決済サービスの名前は50文字まで通知のIDは100文字まで() throws Exception {
		send("p".repeat(50), "evt_1", invoiceId, "3000").andExpect(status().isCreated());
		send("p".repeat(51), "evt_2", invoiceId, "3000").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("provider"))
			.andExpect(jsonPath("$.errors[0].reason").value("Size"));
		send("example-pay", "e".repeat(100), invoiceId, "3000").andExpect(status().isCreated());
		send("example-pay", "e".repeat(101), invoiceId, "3000").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("notificationId"))
			.andExpect(jsonPath("$.errors[0].reason").value("Size"));
	}

	@ParameterizedTest
	@CsvSource(delimiter = '|', value = { "evt\\r\\nFAKE", "evt 1", "evt１" })
	void 通知のIDに使えない文字があれば400で何も残さない(String notificationId) throws Exception {
		send("example-pay", notificationId, invoiceId, "3000").andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value("notificationId"))
			.andExpect(jsonPath("$.errors[0].reason").value("Pattern"));

		assertThat(jdbc.queryForObject("select count(*) from payment_notification", Long.class)).isZero();
	}

	@ParameterizedTest
	@CsvSource({ "0, amount", "-1, amount", "1.5, amount" })
	void 金額が0以下や小数なら400(String amount, String field) throws Exception {
		send("example-pay", "evt_1", invoiceId, amount).andExpect(status().isBadRequest())
			.andExpect(jsonPath("$.errors[0].field").value(field));

		assertThat(jdbc.queryForObject("select count(*) from payment", Long.class)).isZero();
	}

	@Test
	void 知らない項目は無視して受ける() throws Exception {
		mvc.perform(post("/payment-notifications").contentType(MediaType.APPLICATION_JSON).content("""
				{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": %d, "amount": 3000, "extra": 1}
				""".formatted(invoiceId))).andExpect(status().isCreated());
	}

	private ResultActions notify(String notificationId, long invoiceId, long amount) throws Exception {
		return send("example-pay", notificationId, invoiceId, Long.toString(amount));
	}

	/** 値は JSON にそのまま埋め込む（文字列は JSON の書き方のまま。`\r\n` は JSON の中で改行になる）。 */
	private ResultActions send(String provider, String notificationId, long invoiceId, String amount)
			throws Exception {
		return mvc.perform(post("/payment-notifications").contentType(MediaType.APPLICATION_JSON).content("""
				{"provider": "%s", "notificationId": "%s", "invoiceId": %d, "amount": %s}
				""".formatted(provider, notificationId, invoiceId, amount)));
	}

	private ResultActions accept(long id, long invoiceId) throws Exception {
		return mvc.perform(post("/payment-notifications/{id}/accept", id).contentType(MediaType.APPLICATION_JSON)
			.content("""
					{"invoiceId": %d}
					""".formatted(invoiceId)));
	}

	private static long idOf(ResultActions result) throws Exception {
		return ((Number) JsonPath.read(result.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
	}

}
