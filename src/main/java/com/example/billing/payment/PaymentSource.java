package com.example.billing.payment;

/** 入金がどこから来たか（手入力か、決済サービスの通知か）。 */
public enum PaymentSource {

	/** API から手で入れた入金。 */
	MANUAL,

	/** 決済サービスの通知から作った入金。 */
	NOTIFICATION

}
