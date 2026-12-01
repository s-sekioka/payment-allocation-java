package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.example.billing.Tables;
import com.example.billing.TestcontainersConfiguration;
import com.example.billing.audit.AuditLogRepository;
import com.example.billing.audit.AuditResult;
import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.money.Yen;
import com.example.billing.payment.BrokenAllocationServices.CheckedOverpayment;
import com.example.billing.payment.BrokenAllocationServices.NoLock;
import com.example.billing.payment.BrokenAllocationServices.OverpaidException;
import com.example.billing.payment.BrokenAllocationServices.SelfInvokedAudit;
import com.example.billing.payment.BrokenAllocationServices.SynchronizedOnly;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * わざと効かない書き方にすると、{@link PaymentAllocationServiceTest} で確かめた性質が崩れることを示す。
 * ここが緑であることは「この書き方は壊れている」ことの確認で、本番のコードはこう書かない。
 */
@SpringBootTest
@Import({ TestcontainersConfiguration.class, BrokenAllocationServices.class })
class TransactionPitfallsTest {

	@Autowired
	SelfInvokedAudit selfInvokedAudit;

	@Autowired
	CheckedOverpayment checkedOverpayment;

	@Autowired
	NoLock noLock;

	@Autowired
	SynchronizedOnly synchronizedOnly;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceRepository invoices;

	@Autowired
	PaymentRepository payments;

	@Autowired
	AuditLogRepository auditLogs;

	@Autowired
	JdbcTemplate jdbc;

	@BeforeEach
	void clearTables() {
		Tables.clear(jdbc);
	}

	@Test
	void 監査を同じクラスの中から呼ぶとREQUIRES_NEWが効かず失敗の記録も消える() {
		long invoiceId = 請求を作る(10_000);

		assertThatThrownBy(() -> selfInvokedAudit.receive(invoiceId, new Yen(10_001)))
			.isInstanceOf(OverpaymentException.class);

		assertThat(payments.count()).isZero();
		// 本物（別の Bean）なら1件残る
		assertThat(auditLogs.findByResult(AuditResult.FAILURE)).isEmpty();
	}

	@Test
	void チェック例外ではトランザクションが戻らず払いすぎの入金が残る() {
		long invoiceId = 請求を作る(10_000);

		assertThatThrownBy(() -> checkedOverpayment.receive(invoiceId, new Yen(10_001)))
			.isInstanceOf(OverpaidException.class);

		// 本物（非チェック例外）なら0件
		assertThat(payments.count()).isEqualTo(1);
	}

	@Test
	void ロックせずに読むと同時の入金で残高の更新が失われる() throws Exception {
		long invoiceId = 請求を作る(10_000);
		CyclicBarrier afterRead = new CyclicBarrier(2);

		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			Future<?> first = pool.submit(() -> {
				noLock.receive(invoiceId, new Yen(3_000), afterRead);
				return null;
			});
			Future<?> second = pool.submit(() -> {
				noLock.receive(invoiceId, new Yen(3_000), afterRead);
				return null;
			});
			first.get(30, TimeUnit.SECONDS);
			second.get(30, TimeUnit.SECONDS);
		}

		// 2件とも 10,000 円を読んで 7,000 円を書いた。入金は 6,000 円あるのに、残高は 3,000 円しか減っていない
		assertThat(payments.findAll()).extracting(Payment::getAmount).containsExactly(new Yen(3_000), new Yen(3_000));
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
	}

	@Test
	void synchronizedはコミットの前に外れるのでアプリが1台でも残高の更新が失われる() throws Exception {
		long invoiceId = 請求を作る(10_000);
		CountDownLatch firstRead = new CountDownLatch(1);
		CyclicBarrier secondReadBeforeFirstCommit = new CyclicBarrier(2);

		try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
			// 1件目は synchronized を出た後、コミットの直前で、2件目が読み終えるのを待つ
			Future<?> first = pool.submit(() -> synchronizedOnly.receive(invoiceId, new Yen(3_000), firstRead::countDown,
					待ち合わせる(secondReadBeforeFirstCommit)));
			// 1件目が先に synchronized に入ってから、2件目を出す（2件目は1件目が出るまで入れない）
			assertThat(firstRead.await(10, TimeUnit.SECONDS)).isTrue();
			Future<?> second = pool.submit(() -> synchronizedOnly.receive(invoiceId, new Yen(3_000),
					待ち合わせる(secondReadBeforeFirstCommit), () -> {
					}));
			try {
				first.get(30, TimeUnit.SECONDS);
				second.get(30, TimeUnit.SECONDS);
			}
			finally {
				// 1件目が失敗して待ち合わせに来ないとき、2件目に割り込んで止める（待ち合わせの前でも後でも効く）。止めないと、
				// 2件目が 10 秒待ってから終わり、PIT ではその待ちが時間切れになる（殺したと数えられ、変異を流す JVM も立て直しになる）。
				// 2件とも終わっていれば何も起きない
				second.cancel(true);
			}
		}

		// 2件目は、1件目がコミットする前に入って 10,000 円を読んだ。入金は 6,000 円あるのに、残高は 3,000 円しか減っていない
		assertThat(payments.findAll()).extracting(Payment::getAmount).containsExactly(new Yen(3_000), new Yen(3_000));
		assertThat(invoices.findById(invoiceId).orElseThrow().getBalance()).isEqualTo(new Yen(7_000));
	}

	private static Runnable 待ち合わせる(CyclicBarrier barrier) {
		return () -> {
			try {
				barrier.await(10, TimeUnit.SECONDS);
			}
			catch (Exception e) {
				throw new IllegalStateException(e);
			}
		};
	}

	private long 請求を作る(long amount) {
		Customer customer = customers.save(new Customer("株式会社テスト"));
		return invoiceService.create(customer.getId(), new Yen(amount), LocalDate.of(2026, 11, 30)).getId();
	}

}
