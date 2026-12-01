package com.example.billing.payment;

/** 確認待ちでない通知を、認めよう・退けようとした。 */
public class NotificationStateException extends RuntimeException {

	public NotificationStateException(Long id, NotificationStatus status) {
		super("通知 " + id + " は確認待ちではありません（" + status + "）");
	}

}
