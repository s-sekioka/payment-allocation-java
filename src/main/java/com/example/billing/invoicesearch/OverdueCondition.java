package com.example.billing.invoicesearch;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import com.example.billing.invoice.Invoice;
import com.example.billing.invoice.InvoiceStatus;
import org.springframework.data.jpa.domain.Specification;

/**
 * 延滞の決まり（docs/業務の流れ.md の「延滞の一覧と振込日」）。延滞かどうかと何日過ぎたかは、ここでだけ決める。
 * <ul>
 * <li>期日の翌日から延滞（期日は「その日までに払えばよい日」なので、期日の当日は入れない）
 * <li>残高のある請求はすべて入れる（未入金と一部入金）。入金済みは入れない
 * </ul>
 * {@code today} は日本の日付（{@link com.example.billing.time.BusinessDate}）。
 */
record OverdueCondition(LocalDate today) {

	/** 状態は {@code IN}、期日は {@code <}。V4 の索引 {@code ix_invoice_status_due}（状態, 期日, ID）の範囲で読める。 */
	Specification<Invoice> toSpecification() {
		return (invoice, query, cb) -> cb.and(invoice.get("status").in(InvoiceStatus.WITH_BALANCE),
				cb.lessThan(invoice.<LocalDate>get("dueDate"), today));
	}

	/** 期日から何日過ぎたか。延滞の請求なら 1 以上（期日の翌日が 1）。 */
	long daysOverdue(Invoice invoice) {
		return ChronoUnit.DAYS.between(invoice.getDueDate(), today);
	}

}
