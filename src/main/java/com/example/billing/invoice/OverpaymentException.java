package com.example.billing.invoice;

import com.example.billing.money.Yen;

/**
 * 請求残高（その請求のうち、まだ払われていない額）より多い金額を当てようとした。
 * 非チェック例外にしているのは、Spring の {@code @Transactional} が既定で戻すのは非チェック例外だけだから。
 */
public class OverpaymentException extends RuntimeException {

	private final Long invoiceId;

	private final Yen balance;

	private final Yen requested;

	/** 保存前の請求では ID がまだ無い（null）ので、{@code Long} で受ける。 */
	public OverpaymentException(Long invoiceId, Yen balance, Yen requested) {
		super("請求 " + invoiceId + " の残高 " + balance + " 円を超えて " + requested + " 円は当てられません");
		this.invoiceId = invoiceId;
		this.balance = balance;
		this.requested = requested;
	}

	public Long invoiceId() {
		return invoiceId;
	}

	public Yen balance() {
		return balance;
	}

	public Yen requested() {
		return requested;
	}

}
