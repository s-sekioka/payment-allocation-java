package com.example.billing.invoice;

import java.time.LocalDate;

import com.example.billing.money.Yen;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/**
 * 請求を作る API。請求を読む API（詳細・検索・延滞の一覧）は、入金の内訳を添えるので {@code invoicesearch} にある。
 */
@RestController
@RequestMapping("/invoices")
class InvoiceController {

	private final InvoiceService invoiceService;

	InvoiceController(InvoiceService invoiceService) {
		this.invoiceService = invoiceService;
	}

	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	InvoiceResponse create(@Valid @RequestBody CreateInvoiceRequest request) {
		return InvoiceResponse.from(invoiceService.create(request.customerId(), new Yen(request.amount()), request.dueDate()));
	}

	// long でなく Long にして @NotNull で確かめる（理由は PaymentController の ReceivePaymentRequest と同じ）。金額を Yen にするのはコントローラ（理由も同じ）
	record CreateInvoiceRequest(@NotNull Long customerId, @NotNull @Positive Long amount, @NotNull LocalDate dueDate) {
	}

	record InvoiceResponse(long id, long customerId, Yen amount, Yen balance, LocalDate dueDate,
			InvoiceStatus status) {

		static InvoiceResponse from(Invoice invoice) {
			return new InvoiceResponse(invoice.getId(), invoice.getCustomer().getId(), invoice.getAmount(),
					invoice.getBalance(), invoice.getDueDate(), invoice.getStatus());
		}

	}

}
