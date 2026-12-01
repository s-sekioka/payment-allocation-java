package com.example.billing.invoicesearch;

import com.fasterxml.jackson.annotation.JsonUnwrapped;

/**
 * 延滞の一覧の1件。請求の検索の1件（{@link InvoiceSummary}）と同じ項目を同じ階層に並べ、何日過ぎたか（{@code daysOverdue}）を足す。
 */
record OverdueInvoice(@JsonUnwrapped InvoiceSummary invoice, long daysOverdue) {
}
