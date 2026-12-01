package com.example.billing.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.time.LocalDate;

import com.example.billing.customer.Customer;
import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceStatus;
import com.example.billing.invoice.OverpaymentException;
import com.example.billing.money.Yen;
import org.junit.jupiter.api.Test;

class AllocationTest {

	private static final Instant NOW = Instant.parse("2026-11-01T00:00:00Z");

	private static final LocalDate PAID_ON = LocalDate.of(2026, 10, 30);

	private final Invoice invoice = new Invoice(new Customer("株式会社テスト"), new Yen(10_000), LocalDate.of(2026, 11, 30));

	@Test
	void 当てると請求残高と入金のまだ当てていない額が同じだけ減る() {
		Payment payment = Payment.manual(new Yen(5_000), PAID_ON, NOW);

		Allocation allocation = Allocation.apply(payment, invoice, new Yen(3_000));

		assertThat(allocation.getAmount()).isEqualTo(new Yen(3_000));
		assertThat(invoice.getBalance()).isEqualTo(new Yen(7_000));
		assertThat(payment.getUnallocatedAmount()).isEqualTo(new Yen(2_000));
	}

	@Test
	void 入金のまだ当てていない額より多くは当てられない() {
		Payment payment = Payment.manual(new Yen(2_000), PAID_ON, NOW);

		assertThatThrownBy(() -> Allocation.apply(payment, invoice, new Yen(3_000)))
			.isInstanceOf(IllegalArgumentException.class);

		// 入金の側が拒んでも、請求は変わらない
		assertThat(invoice.getBalance()).isEqualTo(new Yen(10_000));
		assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.UNPAID);
	}

	@Test
	void 請求残高より多くは当てられず入金も減らない() {
		Payment payment = Payment.manual(new Yen(20_000), PAID_ON, NOW);

		assertThatThrownBy(() -> Allocation.apply(payment, invoice, new Yen(10_001))).isInstanceOf(OverpaymentException.class);

		assertThat(payment.getUnallocatedAmount()).isEqualTo(new Yen(20_000));
	}

	@Test
	void 入金に0は当てられない() {
		Payment payment = Payment.manual(new Yen(5_000), PAID_ON, NOW);

		assertThatThrownBy(() -> payment.allocate(new Yen(0))).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 金額が0以下の入金は作れない() {
		assertThatThrownBy(() -> Payment.manual(new Yen(0), PAID_ON, NOW)).isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	void 金額が0以下の通知は作れない() {
		assertThatThrownBy(() -> new PaymentNotification("example-pay", "evt_1", 1, new Yen(0), NOW))
			.isInstanceOf(IllegalArgumentException.class);
	}

}
