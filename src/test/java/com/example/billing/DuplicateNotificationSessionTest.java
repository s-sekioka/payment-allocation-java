package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalDate;

import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * 同じ決済の通知が 2 回届いたときの、2 回目の要求の中のセッション（テーマ2の {@code PaymentNotificationService#receive}）。
 * 1 本目のトランザクション（通知を記録する）が一意制約で止まって戻り、2 本目（前の通知を読む）を別に張る。
 * open-in-view を切っているので、2 本はそれぞれ自分のセッションを開いて閉じる（戻した 1 本目のセッションを、2 本目が使い回さない）。
 * open-in-view が有効だと、要求に結び付いた 1 つのセッションを 2 本で使い回すので、このテストは赤になる。
 * <p>
 * Spring の起動を共有するため、注釈は {@link ReadOnlyTransactionTest} とそろえてある。
 */
@SpringBootTest(properties = { "spring.jpa.properties.hibernate.generate_statistics=true", SqlRecorder.PROPERTY })
@AutoConfigureMockMvc
@Import({ TestcontainersConfiguration.class, MutableClock.Config.class })
class DuplicateNotificationSessionTest {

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
	EntityManagerFactory emf;

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		clock.set(Instant.parse("2026-11-02T03:00:00Z"));
		long customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@Test
	void 同じ通知の2回目の要求では記録と前の通知を読むトランザクションがそれぞれ別のセッションを開いて閉じる() throws Exception {
		send().andExpect(status().isCreated());
		Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();

		send().andExpect(status().isOk()).andExpect(jsonPath("$.duplicate").value(true));

		// 1 本目（一意制約で止まって戻す）と 2 本目（前の通知を読む）で、1 つずつ
		assertThat(statistics.getSessionOpenCount()).isEqualTo(2);
		assertThat(statistics.getSessionCloseCount()).isEqualTo(2);
		assertThat(jdbc.queryForObject("select count(*) from payment", Long.class)).isEqualTo(1);
	}

	private ResultActions send() throws Exception {
		return mvc.perform(post("/payment-notifications").contentType(MediaType.APPLICATION_JSON).content("""
				{"provider": "example-pay", "notificationId": "evt_1", "invoiceId": %d, "amount": 3000}
				""".formatted(invoiceId)));
	}

}
