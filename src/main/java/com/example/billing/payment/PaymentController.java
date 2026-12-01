package com.example.billing.payment;

import java.time.LocalDate;

import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceStatus;
import com.example.billing.money.Yen;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** 手で記録する入金の API（{@code POST /invoices/{invoiceId}/payments}）。入金を記録して請求に当てる。 */
@RestController
class PaymentController {

	private final PaymentAllocationService allocationService;

	PaymentController(PaymentAllocationService allocationService) {
		this.allocationService = allocationService;
	}

	@PostMapping("/invoices/{invoiceId}/payments")
	@ResponseStatus(HttpStatus.CREATED)
	AllocationResponse receive(@PathVariable long invoiceId, @Valid @RequestBody ReceivePaymentRequest request) {
		Allocation allocation = allocationService.receive(invoiceId, new Yen(request.amount()), request.paidOn());
		Invoice invoice = allocation.getInvoice();
		Payment payment = allocation.getPayment();
		return new AllocationResponse(payment.getId(), invoice.getId(), allocation.getAmount(), payment.getPaidOn(),
				invoice.getBalance(), invoice.getStatus());
	}

	// long でなく Long にして @NotNull で確かめる。項目が無いときも、他の検証と同じ 400（reason が NotNull）になり、
	// JSON の変換の設定（long に null を入れたときに 0 にするか）に左右されない
	// 金額も Yen でなく Long で受け、@Positive で確かめてからコントローラで Yen にする（0 以下を今までどおり 400、理由 Positive で止めるため）
	// 振込日（paidOn）は銀行の明細の日付で、必ず入れる。未来の日付かどうかは、入金を作るとき（Payment#manual）に確かめる
	record ReceivePaymentRequest(@NotNull @Positive Long amount, @NotNull LocalDate paidOn) {
	}

	record AllocationResponse(long paymentId, long invoiceId, Yen amount, LocalDate paidOn, Yen invoiceBalance,
			InvoiceStatus invoiceStatus) {
	}

}
