package com.example.billing.invoicesearch;

import com.example.billing.web.PageQuery;
import jakarta.validation.Valid;
import org.springframework.data.web.PagedModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * 請求を読む API（詳細 {@code GET /invoices/{id}}・検索 {@code GET /invoices}・延滞の一覧 {@code GET /invoices/overdue}）。
 * 請求を作る API は {@code invoice} にある。
 * 入金の内訳（{@code payment}）を読むので、{@code invoice} に置くと {@code invoice} と {@code payment} が互いに依存する。それを避けて分けた。
 */
@RestController
class InvoiceSearchController {

	private final InvoiceSearchService searchService;

	InvoiceSearchController(InvoiceSearchService searchService) {
		this.searchService = searchService;
	}

	/** 応答は Spring Data の {@link PagedModel}（{@code content} と、{@code page} に size・number・totalElements・totalPages）。 */
	@GetMapping("/invoices")
	PagedModel<InvoiceSummary> search(@Valid @ModelAttribute CustomerCondition customer,
			@Valid @ModelAttribute InvoiceSearchCondition condition, @Valid @ModelAttribute PageQuery page) {
		return new PagedModel<>(searchService.search(customer, condition, page.page(), page.size()));
	}

	/** 応答は検索の1件と同じ形。 */
	@GetMapping("/invoices/{invoiceId}")
	InvoiceSummary detail(@PathVariable long invoiceId) {
		return searchService.detail(invoiceId);
	}

	/**
	 * 今日（日本の日付）の時点で延滞の請求（期日の翌日から・残高のある請求）。取引先（{@code customerId}）でだけ絞れ、省くと全取引先。
	 * 取引先とページの指定、応答の形は検索と同じ。{@code /invoices/{invoiceId}} より、文字どおりのパスのほうが先に当たる。
	 */
	@GetMapping("/invoices/overdue")
	PagedModel<OverdueInvoice> overdue(@Valid @ModelAttribute CustomerCondition customer,
			@Valid @ModelAttribute PageQuery page) {
		return new PagedModel<>(searchService.overdue(customer, page.page(), page.size()));
	}

}
