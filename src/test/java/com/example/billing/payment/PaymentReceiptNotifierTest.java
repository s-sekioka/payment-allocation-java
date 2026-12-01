package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.audit.AuditLogRepository;
import com.example.billing.audit.AuditRecorder;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 入金のお知らせが、コミットした後にだけ出ることを確かめる。
 * あわせて、ふつうの {@code @EventListener} にすると、コミットの前に出て、戻しても出てしまうことを確かめる。
 */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, PaymentReceiptNotifierTest.Config.class })
class PaymentReceiptNotifierTest {

	@MockitoSpyBean
	PaymentReceiptNotifier notifier;

	@Autowired
	PaymentNotificationService service;

	@Autowired
	SwitchableAudit audit;

	@Autowired
	PlainEventListener plainListener;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	PaymentRepository payments;

	@Autowired
	JdbcTemplate jdbc;

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		plainListener.visiblePaymentsAtCall.clear();
		long customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@AfterEach
	void restoreAudit() {
		audit.failSuccess(false);
	}

	@Test
	void お知らせは入金がコミットされた後に出る() {
		List<Long> visibleAtCall = new CopyOnWriteArrayList<>();
		doAnswer(invocation -> {
			visibleAtCall.add(paymentsSeenFromOtherConnection());
			return invocation.callRealMethod();
		}).when(notifier).send(any());

		service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000));

		assertThat(visibleAtCall).containsExactly(1L);
	}

	@Test
	void 後の処理が失敗して戻したらお知らせは出ない() {
		audit.failSuccess(true);

		assertThatThrownBy(() -> service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000)))
			.isInstanceOf(IllegalStateException.class);

		assertThat(payments.count()).isZero();
		verify(notifier, never()).send(any());
	}

	@Test
	void お知らせには入金の中身と当てた額が入る() {
		var receipt = service.receive("example-pay", "evt_1", invoiceId, new Yen(12_000));

		verify(notifier).send(new PaymentReceived(receipt.paymentId(), invoiceId, new Yen(12_000), new Yen(10_000)));
	}

	@Test
	void 同じ通知の2回目ではお知らせを出さない() {
		service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000));

		service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000));

		verify(notifier, times(1)).send(any());
	}

	@Test
	void 確認待ちの通知ではお知らせを出さない() {
		service.receive("example-pay", "evt_1", 999_999, new Yen(3_000));

		verify(notifier, never()).send(any());
	}

	@Test
	void 後の処理が失敗して戻した通知は送り直されたら普通に受ける() {
		audit.failSuccess(true);
		assertThatThrownBy(() -> service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000)))
			.isInstanceOf(IllegalStateException.class);
		audit.failSuccess(false);

		var receipt = service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000));

		assertThat(receipt.duplicate()).isFalse();
		assertThat(payments.count()).isEqualTo(1);
		verify(notifier, times(1)).send(any());
	}

	@Test
	void お知らせが失敗しても入金は確定したまま結果を返す() {
		doThrow(new IllegalStateException("テストのためにお知らせを失敗させた")).when(notifier).send(any());

		var receipt = service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000));

		assertThat(receipt.duplicate()).isFalse();
		assertThat(paymentsSeenFromOtherConnection()).isEqualTo(1);
	}

	@Test
	void ふつうのEventListenerだとコミットの前に呼ばれる() {
		service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000));

		assertThat(plainListener.visiblePaymentsAtCall).containsExactly(0L);
	}

	@Test
	void ふつうのEventListenerだと戻しても呼ばれている() {
		audit.failSuccess(true);

		assertThatThrownBy(() -> service.receive("example-pay", "evt_1", invoiceId, new Yen(3_000)))
			.isInstanceOf(IllegalStateException.class);

		assertThat(payments.count()).isZero();
		assertThat(plainListener.visiblePaymentsAtCall).hasSize(1);
	}

	/**
	 * アプリの接続とは別の接続で、入金の件数を数える。お知らせを出す時点で、入金がほかの接続から見える（コミット済み）かを見る。
	 * コンテナはコンテキストを作るときに立ち上がるので、接続は使うときに張る。
	 */
	static long paymentsSeenFromOtherConnection() {
		JdbcTemplate other = new JdbcTemplate(new DriverManagerDataSource(TestcontainersConfiguration.MYSQL.getJdbcUrl(),
				TestcontainersConfiguration.MYSQL.getUsername(), TestcontainersConfiguration.MYSQL.getPassword()));
		return other.queryForObject("select count(*) from payment", Long.class);
	}

	@TestConfiguration(proxyBeanMethods = false)
	static class Config {

		@Bean
		@Primary
		SwitchableAudit switchableAudit(AuditLogRepository auditLogs, Clock clock) {
			return new SwitchableAudit(auditLogs, clock);
		}

		@Bean
		PlainEventListener plainEventListener() {
			return new PlainEventListener();
		}

	}

	/** 成功の監査を、頼んだときだけ失敗させる。お知らせを出したあとで本体を戻すために使う。 */
	static class SwitchableAudit extends AuditRecorder {

		private final AtomicBoolean failSuccess = new AtomicBoolean();

		SwitchableAudit(AuditLogRepository auditLogs, Clock clock) {
			super(auditLogs, clock);
		}

		// テストに注入されるのはプロキシなので、フィールドを直接触らず public のメソッドで切り替える
		public void failSuccess(boolean fail) {
			failSuccess.set(fail);
		}

		@Override
		@Transactional(propagation = Propagation.MANDATORY)
		public void recordSuccess(String action, long targetId, long paymentId, Yen amount) {
			if (failSuccess.get()) {
				throw new IllegalStateException("テストのために成功の監査を失敗させた");
			}
			super.recordSuccess(action, targetId, paymentId, amount);
		}

	}

	/** わざと効かない書き方: {@code @TransactionalEventListener} でなく、ふつうの {@code @EventListener} で受ける。 */
	static class PlainEventListener {

		final List<Long> visiblePaymentsAtCall = new CopyOnWriteArrayList<>();

		@EventListener
		public void send(PaymentReceived event) {
			visiblePaymentsAtCall.add(paymentsSeenFromOtherConnection());
		}

	}

}
