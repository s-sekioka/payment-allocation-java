package com.example.billing.invoice;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/** 請求の状態（未入金・一部入金・入金済み）。状態は残高から決まる（{@link Invoice#applyPayment}）。 */
public enum InvoiceStatus {

	UNPAID,

	PARTIALLY_PAID,

	PAID;

	/**
	 * 残高のある状態のすべて（今は未入金・一部入金）。状態は残高から決まる（{@link Invoice#applyPayment}: 残高 0 なら入金済み）ので、
	 * この状態すべてで絞ることは、残高があること（V6 の列 {@code has_balance}）で絞ることと同じになる。
	 */
	public static Set<InvoiceStatus> withBalance() {
		return Arrays.stream(values()).filter(InvoiceStatus::hasBalance).collect(Collectors.toUnmodifiableSet());
	}

	/** この状態の請求に残高があるか。状態を足すと、ここがコンパイルエラーになる（{@code default} を書かない）。 */
	private boolean hasBalance() {
		return switch (this) {
			case UNPAID, PARTIALLY_PAID -> true;
			case PAID -> false;
		};
	}

}
