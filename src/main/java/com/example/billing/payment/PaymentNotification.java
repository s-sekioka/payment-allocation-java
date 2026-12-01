package com.example.billing.payment;

import java.time.Instant;
import java.util.regex.Pattern;

import com.example.billing.money.Yen;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * 決済サービスから届いた入金の通知。（決済サービス, 通知の ID）は表の一意制約で1件に限る。
 * 請求は ID だけで持つ（外部キーを張らない理由は V3 のマイグレーションに書いた）。
 */
@Entity
public class PaymentNotification {

	/**
	 * 決済サービスの名前と通知の ID に使える文字。送り手が決めた文字列をログに出すので、改行などで偽の行を作らせない。
	 * API の検証（{@code @Pattern}）でも同じ式を使う。
	 */
	public static final String ALLOWED_ID = "[A-Za-z0-9_.:\\-]+";

	private static final Pattern ALLOWED_ID_PATTERN = Pattern.compile(ALLOWED_ID);

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 50)
	private String provider;

	@Column(nullable = false, length = 100)
	private String notificationId;

	/** 通知に書かれていた請求の ID。無い請求のこともある（そのときは確認待ちになる）。 */
	@Column(nullable = false)
	private long invoiceId;

	@Column(nullable = false)
	private Yen amount;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private NotificationStatus status;

	/** 入金を当てる先にした請求の ID。受けてすぐ入金にしたら通知の請求、担当者が認めたらその人が選んだ請求。入金にする前は null。 */
	private Long appliedInvoiceId;

	@Column(nullable = false)
	private Instant receivedAt;

	protected PaymentNotification() {
	}

	/** 受けたばかりの通知は確認待ち。入金にしたら {@link #process(long)}、退けたら {@link #reject()} で状態を進める。 */
	public PaymentNotification(String provider, String notificationId, long invoiceId, Yen amount,
			Instant receivedAt) {
		requireAllowed("決済サービスの名前", provider);
		requireAllowed("通知の ID", notificationId);
		if (!amount.isPositive()) {
			throw new IllegalArgumentException("通知の金額は正の数にします: " + amount);
		}
		this.provider = provider;
		this.notificationId = notificationId;
		this.invoiceId = invoiceId;
		this.amount = amount;
		this.status = NotificationStatus.PENDING;
		this.receivedAt = receivedAt;
	}

	private static void requireAllowed(String name, String value) {
		if (value == null || !ALLOWED_ID_PATTERN.matcher(value).matches()) {
			throw new IllegalArgumentException(name + "に使えない文字があります");
		}
	}

	/** 入金にした。確認待ちからだけ進める。 */
	void process(long appliedInvoiceId) {
		requirePending();
		this.status = NotificationStatus.PROCESSED;
		this.appliedInvoiceId = appliedInvoiceId;
	}

	/** 本物の入金ではないとして退けた。確認待ちからだけ進める。 */
	void reject() {
		requirePending();
		status = NotificationStatus.REJECTED;
	}

	/** 確認待ちでなければ {@link NotificationStateException}。状態の確かめはここに置き、呼ぶ側が先に確かめたいときもこれを呼ぶ。 */
	void requirePending() {
		if (status != NotificationStatus.PENDING) {
			throw new NotificationStateException(id, status);
		}
	}

	/** 同じ通知の ID なら中身も同じはず。違えば、送る側の不具合かなりすましなので、同じ通知とは見なさない。 */
	boolean hasSameContent(long otherInvoiceId, Yen otherAmount) {
		return invoiceId == otherInvoiceId && amount.equals(otherAmount);
	}

	public Long getId() {
		return id;
	}

	public String getProvider() {
		return provider;
	}

	public String getNotificationId() {
		return notificationId;
	}

	public long getInvoiceId() {
		return invoiceId;
	}

	public Yen getAmount() {
		return amount;
	}

	public NotificationStatus getStatus() {
		return status;
	}

	public Long getAppliedInvoiceId() {
		return appliedInvoiceId;
	}

	public Instant getReceivedAt() {
		return receivedAt;
	}

}
