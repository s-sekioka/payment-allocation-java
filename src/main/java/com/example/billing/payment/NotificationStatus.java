package com.example.billing.payment;

/** 決済の通知の状態（確認待ち・入金にした・退けた）。 */
public enum NotificationStatus {

	/** 確認待ち。受けたばかりの通知と、請求が無くて入金にできなかった通知。 */
	PENDING,

	/** 入金にした（受けてすぐ、または担当者が認めて）。 */
	PROCESSED,

	/** 本物の入金ではないとして、担当者が退けた。 */
	REJECTED

}
