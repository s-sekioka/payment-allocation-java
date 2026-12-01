package com.example.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import com.example.billing.customer.Customer;
import com.example.billing.customer.CustomerRepository;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceRepository;
import com.example.billing.invoice.InvoiceService;
import com.example.billing.money.Yen;
import org.hibernate.LazyInitializationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.support.OpenEntityManagerInViewInterceptor;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * open-in-view を切った（application.properties）ことと、遅延読み込みの関連を触ったときの JPA の振る舞いを確かめる。
 * <ul>
 * <li>open-in-view が切れていることを確かめるのは 1 件目（Web の要求の間セッションを開いておく仕組みの Bean が無い）だけ
 * <li>残りの 3 件はリポジトリを直接呼ぶので、open-in-view の設定によらない JPA の振る舞いを示す（トランザクションの外で取引先の名前を触ると例外、
 * ID だけなら読める、トランザクションの中なら読める）
 * </ul>
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class OpenInViewTest {

	@Autowired
	ApplicationContext context;

	@Autowired
	CustomerRepository customers;

	@Autowired
	InvoiceService invoiceService;

	@Autowired
	InvoiceRepository invoices;

	@Autowired
	TransactionTemplate tx;

	@Autowired
	JdbcTemplate jdbc;

	long customerId;

	long invoiceId;

	@BeforeEach
	void prepare() {
		Tables.clear(jdbc);
		customerId = customers.save(new Customer("株式会社テスト")).getId();
		invoiceId = invoiceService.create(customerId, new Yen(10_000), LocalDate.of(2026, 11, 30)).getId();
	}

	@Test
	void Webの要求の間セッションを開いておく仕組みは登録されていない() {
		// open-in-view が有効なら、Spring Boot がこの仕組みを Spring MVC に登録する
		assertThat(context.getBeansOfType(OpenEntityManagerInViewInterceptor.class)).isEmpty();
	}

	@Test
	void トランザクションの外で取引先の名前を読むとLazyInitializationExceptionになる() {
		// findById のトランザクションはここで終わり、セッションも閉じる。取引先はまだ読んでいない代理のまま
		Invoice invoice = invoices.findById(invoiceId).orElseThrow();

		assertThatThrownBy(() -> invoice.getCustomer().getName()).isInstanceOf(LazyInitializationException.class);
	}

	@Test
	void 取引先のIDだけならトランザクションの外でも読める() {
		Invoice invoice = invoices.findById(invoiceId).orElseThrow();

		// 代理は ID を持っているので、DB に読みに行かない
		assertThat(invoice.getCustomer().getId()).isEqualTo(customerId);
	}

	@Test
	void トランザクションの中なら取引先の名前を読める() {
		String name = tx.execute(status -> invoices.findById(invoiceId).orElseThrow().getCustomer().getName());

		assertThat(name).isEqualTo("株式会社テスト");
	}

}
