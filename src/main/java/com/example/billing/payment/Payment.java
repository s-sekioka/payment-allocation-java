package com.example.billing.payment;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

import com.example.billing.money.Yen;
import com.example.billing.time.BusinessDate;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;

/**
 * 入金。金額・まだ当てていない額・受け付けた時刻・振込日・入力元を持つ。
 * 手入力（{@code manual}）と決済の通知から（{@code fromNotification}）の 2 つの作るメソッドがあり、金額と振込日の決まり、まだ当てていない額を超えて当てない決まりは、この中で確かめる。
 */
@Entity
public class Payment {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false)
	private Yen amount;

	/** まだどの請求にも当てていない額。通知で請求残高より多く届いた分が残る（預り金・返金の処理は作らない）。 */
	@Column(nullable = false)
	private Yen unallocatedAmount;

	/** このシステムが入金を受け付けた時刻。実際にお金が届いた日（振込日）ではない。 */
	@Column(nullable = false)
	private Instant receivedAt;

	/**
	 * 振込日（日本の日付）。手で記録する入金は、担当者が銀行の明細の日付を入れる。決済サービスの通知から作る入金は、通知を受けた日。
	 * 期日と比べて遅れたかは出さない（見る人が比べる）。
	 */
	@Column(nullable = false)
	private LocalDate paidOn;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 20)
	private PaymentSource source;

	/** 決済サービスの通知から作った入金なら、その通知。手入力の入金では null。 */
	@OneToOne(fetch = FetchType.LAZY)
	@JoinColumn(name = "notification_id")
	private PaymentNotification notification;

	protected Payment() {
	}

	private Payment(Yen amount, LocalDate paidOn, Instant receivedAt, PaymentSource source,
			PaymentNotification notification) {
		if (!amount.isPositive()) {
			throw new IllegalArgumentException("入金の金額は正の数にします: " + amount);
		}
		this.amount = amount;
		this.unallocatedAmount = amount;
		this.paidOn = Objects.requireNonNull(paidOn);
		this.receivedAt = Objects.requireNonNull(receivedAt);
		this.source = source;
		this.notification = notification;
	}

	/**
	 * 手で記録する入金。記録するのはいつも振り込まれた後なので、受け付けた日（日本の日付）より後の振込日は受けない。
	 * 請求を作る前の日付（前払い）は、明細にあれば本当のことなので受ける。
	 * ただし {@link BusinessDate#MIN_DATE} より前は受けない（技術の下限）。
	 */
	public static Payment manual(Yen amount, LocalDate paidOn, Instant receivedAt) {
		LocalDate receivedOn = BusinessDate.of(receivedAt);
		if (paidOn.isAfter(receivedOn)) {
			throw new FuturePaidOnException(paidOn, receivedOn);
		}
		if (paidOn.isBefore(BusinessDate.MIN_DATE)) {
			throw new PaidOnBeforeMinimumException(paidOn, BusinessDate.MIN_DATE);
		}
		return new Payment(amount, paidOn, receivedAt, PaymentSource.MANUAL, null);
	}

	/**
	 * {@link PaymentNotificationService} からだけ呼ぶ。入金にした通知（{@code process} の後）からだけ作れる。
	 * 振込日は、通知を受けた日（日本の日付）。担当者が確認待ちの通知を後で認めたときも、認めた日（{@code receivedAt}）ではない。
	 */
	static Payment fromNotification(PaymentNotification notification, Instant receivedAt) {
		if (notification.getStatus() != NotificationStatus.PROCESSED) {
			throw new IllegalStateException("入金にした通知からだけ入金を作れます: " + notification.getStatus());
		}
		return new Payment(notification.getAmount(), BusinessDate.of(notification.getReceivedAt()), receivedAt,
				PaymentSource.NOTIFICATION, notification);
	}

	/** {@link Allocation#apply} からだけ呼ぶ。当てる前に、請求を変える前の確かめにも使う。 */
	void checkAllocatable(Yen allocated) {
		if (!allocated.isPositive() || allocated.isGreaterThan(unallocatedAmount)) {
			throw new IllegalArgumentException(
					"当てる額は正で、まだ当てていない額（" + unallocatedAmount + "）までにします: " + allocated);
		}
	}

	/** {@link Allocation#apply} からだけ呼ぶ。 */
	void allocate(Yen allocated) {
		checkAllocatable(allocated);
		unallocatedAmount = unallocatedAmount.minus(allocated);
	}

	public Long getId() {
		return id;
	}

	public Yen getAmount() {
		return amount;
	}

	public Yen getUnallocatedAmount() {
		return unallocatedAmount;
	}

	public Instant getReceivedAt() {
		return receivedAt;
	}

	public LocalDate getPaidOn() {
		return paidOn;
	}

	public PaymentSource getSource() {
		return source;
	}

	/** 当てた額（入金の額から、まだ当てていない額を引いたもの）。 */
	Yen getAllocatedAmount() {
		return amount.minus(unallocatedAmount);
	}

}
