package com.example.billing.invoice;

import java.time.LocalDate;

/**
 * 請求の期日が、受けられる下限（{@link com.example.billing.time.BusinessDate#MIN_DATE}）より前だった。
 * 下限は DB の日付の型が保証する範囲から来る技術の下限で、業務の下限ではない（過去の期日は受ける）。
 */
public class DueDateBeforeMinimumException extends RuntimeException {

	private final LocalDate dueDate;

	private final LocalDate minimum;

	DueDateBeforeMinimumException(LocalDate dueDate, LocalDate minimum) {
		super("期日 " + dueDate + " が、受けられる下限 " + minimum + " より前です");
		this.dueDate = dueDate;
		this.minimum = minimum;
	}

	public LocalDate dueDate() {
		return dueDate;
	}

	public LocalDate minimum() {
		return minimum;
	}

}
