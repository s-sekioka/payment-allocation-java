package com.example.billing.payment;

/** 決済の通知が無い。{@code ApiExceptionHandler} が 404 にする。 */
public class NotificationNotFoundException extends RuntimeException {

	public NotificationNotFoundException(long id) {
		super("通知が見つかりません: " + id);
	}

}
