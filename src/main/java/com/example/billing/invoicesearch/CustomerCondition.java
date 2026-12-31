package com.example.billing.invoicesearch;

import com.example.billing.invoice.Invoice;
import jakarta.validation.constraints.Positive;
import org.springframework.data.jpa.domain.Specification;

/**
 * 取引先で絞る条件（{@code customerId}）。請求の検索（{@code GET /invoices}）と延滞の一覧（{@code GET /invoices/overdue}）で同じ決まりを使う。
 * 省くと絞らない（全取引先）。0 以下は 400。無い取引先は誤りにせず、当たる請求が無いので空の一覧になる。
 * ページの指定（{@code PageQuery}）と同じく、ほかの条件とは別にクエリから受ける。
 */
record CustomerCondition(@Positive Long customerId) {

	/** 取引先で絞るか。 */
	boolean isSpecified() {
		return customerId != null;
	}

	/** 省いたら WHERE に出さない。取引先は請求の {@code customer_id} の列で比べる（取引先の表を結合しない）。 */
	Specification<Invoice> toSpecification() {
		if (!isSpecified()) {
			return Specification.unrestricted();
		}
		return (invoice, query, cb) -> cb.equal(invoice.get("customer").get("id"), customerId);
	}

}
