package com.example.billing.payment;

import com.example.billing.money.Yen;

/** 入金を記録して消し込んだ、という出来事。コミットした後に入金のお知らせを出すために使う。 */
public record PaymentReceived(long paymentId, long invoiceId, Yen amount, Yen allocatedAmount) {
}
