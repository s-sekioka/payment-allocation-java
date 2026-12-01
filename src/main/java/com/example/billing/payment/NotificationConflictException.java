package com.example.billing.payment;

import com.example.billing.money.Yen;

/** 同じ通知の ID で、中身（請求・金額）が前に受けたものと違う通知が来た。前に受けた記録は変えない。 */
public class NotificationConflictException extends RuntimeException {

	private final String provider;

	private final String notificationId;

	private final long invoiceId;

	private final Yen amount;

	public NotificationConflictException(String provider, String notificationId, long invoiceId, Yen amount) {
		super("通知 " + provider + "/" + notificationId + " は、別の中身で受け付け済みです");
		this.provider = provider;
		this.notificationId = notificationId;
		this.invoiceId = invoiceId;
		this.amount = amount;
	}

	public String provider() {
		return provider;
	}

	public String notificationId() {
		return notificationId;
	}

	/** 拒んだ通知に書かれていた請求の ID。 */
	public long invoiceId() {
		return invoiceId;
	}

	/** 拒んだ通知に書かれていた金額。この通知のお金の記録はログにしか残らない。 */
	public Yen amount() {
		return amount;
	}

}
