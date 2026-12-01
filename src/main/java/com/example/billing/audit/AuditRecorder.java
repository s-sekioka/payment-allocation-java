package com.example.billing.audit;

import java.time.Clock;

import com.example.billing.money.Yen;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 監査の記録を書く。
 * 呼ぶ側とは別の Bean にしている。同じクラスの中から呼ぶとプロキシを通らず、
 * {@code @Transactional} の指定（MANDATORY・NEVER）が効かないため。
 * 記録の時刻は、入金の受付時刻と同じ {@code Clock} の Bean から取る（テストで時計を差し替えても、入金と監査の時刻がそろう）。
 */
@Component
public class AuditRecorder {

	private final AuditLogRepository auditLogs;

	private final Clock clock;

	public AuditRecorder(AuditLogRepository auditLogs, Clock clock) {
		this.auditLogs = auditLogs;
		this.clock = clock;
	}

	/**
	 * 成功は、本体と同じトランザクションで書く。本体が戻ったら成功の記録も消えるのが正しい。
	 * 本体のトランザクションの外から呼ぶのは誤りなので、MANDATORY で弾く。
	 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordSuccess(String action, long targetId, long paymentId, Yen amount) {
		auditLogs.save(AuditLog.success(action, targetId, paymentId, amount, clock.instant()));
	}

	/** 入金を作らずに終えた判断も、本体と同じトランザクションで書く。 */
	@Transactional(propagation = Propagation.MANDATORY)
	public void recordDecision(String action, long targetId, Yen amount, String reason) {
		auditLogs.save(AuditLog.decision(action, targetId, amount, reason, clock.instant()));
	}

	/**
	 * 失敗は、本体のトランザクションを戻した後（外）で書き、すぐ確定する（保存のトランザクションはリポジトリが張る）。
	 * 本体のトランザクションの中から呼ぶのは誤りなので、NEVER で弾く。テーマ1では REQUIRES_NEW で本体の中から書いていたが、
	 * 本体の接続とロックを持ったままもう 1 本の接続を待ち、接続が足りないと止まって記録も消えた（テーマ4）。
	 */
	@Transactional(propagation = Propagation.NEVER)
	public void recordFailure(String action, long targetId, Yen amount, String reason) {
		auditLogs.save(AuditLog.failure(action, targetId, amount, reason, clock.instant()));
	}

}
