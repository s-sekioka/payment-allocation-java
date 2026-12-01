package com.example.billing.invoice;

/** 請求が無い。{@code ApiExceptionHandler} が 404 にする。 */
public class InvoiceNotFoundException extends RuntimeException {

	public InvoiceNotFoundException(long invoiceId) {
		super("請求が見つかりません: " + invoiceId);
	}

}
