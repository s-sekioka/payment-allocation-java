package com.example.billing.audit;

import java.time.Instant;
import java.util.Objects;

import com.example.billing.money.Yen;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;

/**
 * 監査の記録。入金を当てた・当てられなかった・確認待ちの通知を退けた、などを 1 行ずつ残す。
 * 作るのは {@code success}・{@code decision}・{@code failure} の 3 つの作るメソッドからだけ。
 */
@Entity
public class AuditLog {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(nullable = false, length = 50)
	private String action;

	/** 対象（今は請求）の ID。外部キーは張らない（理由は V1 のマイグレーション）。 */
	@Column(nullable = false)
	private long targetId;

	/** 成功のときの入金の ID。失敗のときは入金を戻すので無い。 */
	private Long paymentId;

	/** 入金の金額（届いた額）。失敗のときは、当てようとした額。列を後から足した（V2）ので、前の行は null。新しく作る行には必ず入れる（作るメソッドで確かめる）。 */
	private Yen amount;

	@Enumerated(EnumType.STRING)
	@Column(nullable = false, length = 10)
	private AuditResult result;

	@Column(length = 255)
	private String reason;

	@Column(nullable = false)
	private Instant recordedAt;

	protected AuditLog() {
	}

	private AuditLog(String action, long targetId, Long paymentId, Yen amount, AuditResult result, String reason,
			Instant recordedAt) {
		this.action = action;
		this.targetId = targetId;
		this.paymentId = paymentId;
		this.amount = Objects.requireNonNull(amount);
		this.result = result;
		this.reason = reason;
		this.recordedAt = Objects.requireNonNull(recordedAt);
	}

	public static AuditLog success(String action, long targetId, long paymentId, Yen amount, Instant recordedAt) {
		return new AuditLog(action, targetId, paymentId, amount, AuditResult.SUCCESS, null, recordedAt);
	}

	/** 入金を作らずに終えた判断（確認待ちの通知を退けた など）。理由に、何を判断したかを書く。 */
	public static AuditLog decision(String action, long targetId, Yen amount, String reason, Instant recordedAt) {
		return new AuditLog(action, targetId, null, amount, AuditResult.SUCCESS, reason, recordedAt);
	}

	public static AuditLog failure(String action, long targetId, Yen amount, String reason, Instant recordedAt) {
		return new AuditLog(action, targetId, null, amount, AuditResult.FAILURE, reason, recordedAt);
	}

	public long getTargetId() {
		return targetId;
	}

	public Long getPaymentId() {
		return paymentId;
	}

	public Yen getAmount() {
		return amount;
	}

	public String getReason() {
		return reason;
	}

}
