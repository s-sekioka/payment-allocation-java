package com.example.billing.payment;

import java.time.LocalDate;

/** 手で記録する入金の振込日が、受け付けた日（日本の日付）より後だった。記録するのは振り込まれた後なので、未来の振込日は誤り。 */
public class FuturePaidOnException extends RuntimeException {

	private final LocalDate paidOn;

	private final LocalDate receivedOn;

	FuturePaidOnException(LocalDate paidOn, LocalDate receivedOn) {
		super("振込日 " + paidOn + " が、受け付けた日 " + receivedOn + "（日本の日付）より後です");
		this.paidOn = paidOn;
		this.receivedOn = receivedOn;
	}

	public LocalDate paidOn() {
		return paidOn;
	}

	public LocalDate receivedOn() {
		return receivedOn;
	}

}
