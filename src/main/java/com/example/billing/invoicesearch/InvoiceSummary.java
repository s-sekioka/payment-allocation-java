package com.example.billing.invoicesearch;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceStatus;
import com.example.billing.money.Yen;
import com.example.billing.payment.Allocation;
import com.example.billing.payment.Payment;
import com.example.billing.payment.PaymentSource;

/**
 * 請求の1件。請求の詳細（{@code GET /invoices/{id}}）と検索（{@code GET /invoices}）の1件は、この形で揃える。
 * 項目は、請求を作る API の応答（{@code POST /invoices}）に、取引先の名前と入金の内訳（{@code allocations}）を足したもの。
 * 取引先・入金は遅延読み込みなので、トランザクションの中で作ること（open-in-view を切っているので、外で作ると失敗する）。
 */
record InvoiceSummary(long id, long customerId, String customerName, Yen amount, Yen balance, LocalDate dueDate,
		InvoiceStatus status, List<AllocationLine> allocations) {

	static InvoiceSummary of(Invoice invoice, List<Allocation> allocations) {
		return new InvoiceSummary(invoice.getId(), invoice.getCustomer().getId(), invoice.getCustomer().getName(),
				invoice.getAmount(), invoice.getBalance(), invoice.getDueDate(), invoice.getStatus(),
				allocations.stream().map(AllocationLine::of).toList());
	}

	/**
	 * その請求に当てた消し込みの1件。{@code amount} は入金の額ではなく、この請求に当てた額。
	 * {@code paidOn} は振込日（日本の日付）、{@code receivedAt} はこのシステムが入金を受け付けた時刻（UTC）。
	 */
	record AllocationLine(long paymentId, Yen amount, LocalDate paidOn, Instant receivedAt, PaymentSource source) {

		static AllocationLine of(Allocation allocation) {
			Payment payment = allocation.getPayment();
			return new AllocationLine(payment.getId(), allocation.getAmount(), payment.getPaidOn(),
					payment.getReceivedAt(), payment.getSource());
		}

	}

}
