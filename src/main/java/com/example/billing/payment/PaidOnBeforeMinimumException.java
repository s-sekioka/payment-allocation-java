package com.example.billing.payment;

import java.time.LocalDate;

/**
 * 手で記録する入金の振込日が、受けられる下限（{@link com.example.billing.time.BusinessDate#MIN_DATE}）より前だった。
 * 下限は DB の日付の型が保証する範囲から来る技術の下限で、業務の下限ではない（前払いは受ける）。
 */
public class PaidOnBeforeMinimumException extends RuntimeException {

	private final LocalDate paidOn;

	private final LocalDate minimum;

	PaidOnBeforeMinimumException(LocalDate paidOn, LocalDate minimum) {
		super("振込日 " + paidOn + " が、受けられる下限 " + minimum + " より前です");
		this.paidOn = paidOn;
		this.minimum = minimum;
	}

	public LocalDate paidOn() {
		return paidOn;
	}

	public LocalDate minimum() {
		return minimum;
	}

}
