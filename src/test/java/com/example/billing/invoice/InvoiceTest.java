package com.example.billing.invoice;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;

import com.example.billing.customer.Customer;
import com.example.billing.money.Yen;
import org.junit.jupiter.api.Test;

class InvoiceTest {

	private static final LocalDate DUE = LocalDate.of(2026, 11, 30);

	private final Customer customer = new Customer("株式会社テスト");

	@Test
	void 作った請求は残高が金額と同じで未入金() {
		Invoice invoice = new Invoice(customer, new Yen(10_000), DUE);

		assertThat(invoice.getBalance()).isEqualTo(new Yen(10_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.UNPAID);
	}

	@Test
	void 金額が0以下の請求は作れない() {
		assertThatThrownBy(() -> new Invoice(customer, new Yen(0), DUE)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 期日が過去の請求も作れる() {
		assertThat(new Invoice(customer, new Yen(10_000), LocalDate.of(2000, 1, 1)).getDueDate())
			.isEqualTo(LocalDate.of(2000, 1, 1));
	}

	@Test
	void 期日が1000年1月1日なら作れる() {
		// 下限は MySQL の DATE が保証する範囲から来る技術の下限で、業務の下限ではない（過去の期日はここまで受ける）
		assertThat(new Invoice(customer, new Yen(10_000), LocalDate.of(1000, 1, 1)).getDueDate())
			.isEqualTo(LocalDate.of(1000, 1, 1));
	}

	@Test
	void 期日が1000年1月1日より前の請求は作れない() {
		assertThatThrownBy(() -> new Invoice(customer, new Yen(10_000), LocalDate.of(999, 12, 31)))
			.isInstanceOfSatisfying(DueDateBeforeMinimumException.class, e -> {
				assertThat(e.dueDate()).isEqualTo(LocalDate.of(999, 12, 31));
				assertThat(e.minimum()).isEqualTo(LocalDate.of(1000, 1, 1));
			});
		assertThatThrownBy(() -> new Invoice(customer, new Yen(10_000), LocalDate.of(0, 6, 1)))
			.isInstanceOf(DueDateBeforeMinimumException.class);
	}

	@Test
	void 期日が9999年12月31日なら作れる() {
		// 上限は MySQL の DATE が保証する範囲から来る技術の上限で、業務の上限ではない
		assertThat(new Invoice(customer, new Yen(10_000), LocalDate.of(9999, 12, 31)).getDueDate())
			.isEqualTo(LocalDate.of(9999, 12, 31));
	}

	@Test
	void 期日が9999年12月31日より後の請求は作れない() {
		assertThatThrownBy(() -> new Invoice(customer, new Yen(10_000), LocalDate.of(10_000, 1, 1)))
			.isInstanceOfSatisfying(DueDateAfterMaximumException.class, e -> {
				assertThat(e.dueDate()).isEqualTo(LocalDate.of(10_000, 1, 1));
				assertThat(e.maximum()).isEqualTo(LocalDate.of(9999, 12, 31));
			});
	}

	@Test
	void 期日がnullの請求は作れない() {
		assertThatThrownBy(() -> new Invoice(customer, new Yen(10_000), null)).isInstanceOf(NullPointerException.class);
	}

	@Test
	void 一部を当てると残高が減って一部入金になる() {
		Invoice invoice = new Invoice(customer, new Yen(10_000), DUE);

		invoice.applyPayment(new Yen(3_000));

		assertThat(invoice.getBalance()).isEqualTo(new Yen(7_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
	}

	@Test
	void 残高ちょうどを当てると入金済みになる() {
		Invoice invoice = new Invoice(customer, new Yen(10_000), DUE);

		invoice.applyPayment(new Yen(10_000));

		assertThat(invoice.getBalance()).isEqualTo(Yen.ZERO);
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
	}

	@Test
	void 残高を1円でも超えると当てず残高も変えない() {
		Invoice invoice = new Invoice(customer, new Yen(10_000), DUE);
		invoice.applyPayment(new Yen(3_000));

		assertThatThrownBy(() -> invoice.applyPayment(new Yen(7_001))).isInstanceOfSatisfying(OverpaymentException.class,
				e -> {
					assertThat(e.balance()).isEqualTo(new Yen(7_000));
					assertThat(e.requested()).isEqualTo(new Yen(7_001));
				});
		assertThat(invoice.getBalance()).isEqualTo(new Yen(7_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
	}

	@Test
	void 金額が0以下の入金は当てない() {
		Invoice invoice = new Invoice(customer, new Yen(10_000), DUE);

		assertThatThrownBy(() -> invoice.applyPayment(new Yen(0))).isInstanceOf(IllegalArgumentException.class);
		assertThat(invoice.getBalance()).isEqualTo(new Yen(10_000));
	}

}
