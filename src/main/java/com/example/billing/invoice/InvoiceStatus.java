package com.example.billing.invoice;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/** 請求の状態（未入金・一部入金・入金済み）。状態は残高から決まる（{@link Invoice#applyPayment}）。 */
public enum InvoiceStatus {

	UNPAID,

	PARTIALLY_PAID,

	PAID;

	/**
	 * 残高のある状態（未入金・一部入金）。状態は残高から決まる（{@link Invoice#applyPayment}: 残高 0 なら入金済み）ので、
	 * 残高のある請求を、状態の索引（V4 の {@code ix_invoice_status_due}）で探せる。
	 */
	public static final Set<InvoiceStatus> WITH_BALANCE = Collections.unmodifiableSet(EnumSet.of(UNPAID, PARTIALLY_PAID));

}
