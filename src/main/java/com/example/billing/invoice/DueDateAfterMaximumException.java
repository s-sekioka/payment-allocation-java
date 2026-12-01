package com.example.billing.invoice;

import java.time.LocalDate;

/**
 * 請求の期日が、受けられる上限（{@link com.example.billing.time.BusinessDate#MAX_DATE}）より後だった。
 * 上限は DB の日付の型が保証する範囲から来る技術の上限で、業務の上限ではない。
 */
public class DueDateAfterMaximumException extends RuntimeException {

	private final LocalDate dueDate;

	private final LocalDate maximum;

	DueDateAfterMaximumException(LocalDate dueDate, LocalDate maximum) {
		super("期日 " + dueDate + " が、受けられる上限 " + maximum + " より後です");
		this.dueDate = dueDate;
		this.maximum = maximum;
	}

	public LocalDate dueDate() {
		return dueDate;
	}

	public LocalDate maximum() {
		return maximum;
	}

}
