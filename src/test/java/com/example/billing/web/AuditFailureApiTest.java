package com.example.billing.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.LocalDate;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.audit.AuditLogRepository;
import com.example.billing.audit.AuditRecorder;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import com.jayway.jsonpath.JsonPath;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 監査が書けないときの応答を、アプリを実際のポートで起動して確かめる。
 * 500 の形は、MockMvc ではなく実際のサーバーで見る。
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
@Import({ TestcontainersConfiguration.class, AuditFailureApiTest.FailingAudit.class })
@ExtendWith(OutputCaptureExtension.class)
class AuditFailureApiTest {

	@LocalServerPort
	int port;

	@Autowired
	JdbcTemplate jdbc;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	InvoiceRepository invoices;

	@Autowired
	AuditLogRepository auditLogs;

	final HttpClient http = HttpClient.newHttpClient();

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		long customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@Test
	void 失敗の監査が書けなくても払いすぎの409を返しERRORのログに残す(CapturedOutput output) throws Exception {
		HttpResponse<String> response = pay(10_001);

		assertThat(response.statusCode()).isEqualTo(409);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("application/problem+json"));
		assertThat(count("payment")).isZero();
		assertThat(auditLogs.count()).isZero();
		assertThat(output).contains("ERROR")
			.contains("払いすぎの監査を書けませんでした: invoiceId=" + invoiceId + " requested=10001 balance=10000");
	}

	@Test
	void 想定外の例外は決まった文の500のProblemDetailで返しERRORのログに出す(CapturedOutput output) throws Exception {
		HttpResponse<String> response = pay(3_000);

		assertThat(response.statusCode()).isEqualTo(500);
		assertThat(response.headers().firstValue("Content-Type")).hasValueSatisfying(
				type -> assertThat(type).startsWith("application/problem+json"));
		assertThat((String) JsonPath.read(response.body(), "$.detail")).isEqualTo("サーバーの内部で処理に失敗しました");
		assertThat(response.body()).doesNotContain("監査の表に書けない");
		assertThat(output).contains("ERROR").contains("想定外の例外").contains("監査の表に書けない");
	}

	@Test
	void 成功の監査が書けないと入金ごと戻す() throws Exception {
		pay(3_000);

		assertThat(count("payment")).isZero();
		assertThat(count("allocation")).isZero();
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(10_000));
	}

	private HttpResponse<String> pay(long amount) throws Exception {
		HttpRequest request = HttpRequest
			.newBuilder(URI.create("http://localhost:" + port + "/invoices/" + invoiceId + "/payments"))
			.header("Content-Type", "application/json")
			.POST(HttpRequest.BodyPublishers.ofString("{\"amount\": " + amount + ", \"paidOn\": \"2026-10-01\"}"))
			.build();
		return http.send(request, HttpResponse.BodyHandlers.ofString());
	}

	private long count(String table) {
		return jdbc.queryForObject("select count(*) from " + table, Long.class);
	}

	/** 監査の表に書けない状態を、テストの側だけで作る。 */
	@TestConfiguration(proxyBeanMethods = false)
	static class FailingAudit {

		@Bean
		@Primary
		AuditRecorder failingAuditRecorder(AuditLogRepository auditLogs, Clock clock) {
			return new FailingAuditRecorder(auditLogs, clock);
		}

	}

	static class FailingAuditRecorder extends AuditRecorder {

		FailingAuditRecorder(AuditLogRepository auditLogs, Clock clock) {
			super(auditLogs, clock);
		}

		@Override
		@Transactional(propagation = Propagation.MANDATORY)
		public void recordSuccess(String action, long targetId, long paymentId, Yen amount) {
			throw new DataAccessResourceFailureException("監査の表に書けない（テストで起こした失敗）");
		}

		@Override
		@Transactional(propagation = Propagation.NEVER)
		public void recordFailure(String action, long targetId, Yen amount, String reason) {
			throw new DataAccessResourceFailureException("監査の表に書けない（テストで起こした失敗）");
		}

	}

}
