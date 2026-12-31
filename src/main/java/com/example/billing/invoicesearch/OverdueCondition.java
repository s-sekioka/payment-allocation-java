package com.example.billing.invoicesearch;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import com.example.billing.invoice.Invoice;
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

	/**
	 * 残高があるかは {@code =}、期日は {@code <}。V6 の索引 {@code ix_invoice_has_balance_due}（残高があるか, 期日, ID）を期日の順に読み、
	 * 並べ替えずに 1 ページ分で止まれる。状態の {@code IN} で絞ると、古い入金済みの請求を大量に読み飛ばすことがある（V6 のコメント）。
	 */
	Specification<Invoice> toSpecification() {
		return (invoice, query, cb) -> cb.and(cb.equal(invoice.get("hasBalance"), true),
				cb.lessThan(invoice.<LocalDate>get("dueDate"), today));
	}

	/**
	 * 条件の列（残高があるか・期日）と並びの列（期日・ID）が、1つの索引（{@code ix_invoice_has_balance_due}）にそろうか。
	 * 取引先でも絞ると、取引先と残高があるかの両方を持つ索引が無いので、そろわない。
	 */
	boolean fitsOneIndex(CustomerCondition customer) {
		return !customer.isSpecified();
	}

	/** 期日から何日過ぎたか。延滞の請求なら 1 以上（期日の翌日が 1）。 */
	long daysOverdue(Invoice invoice) {
		return ChronoUnit.DAYS.between(invoice.getDueDate(), today);
	}

}
