package com.example.billing.audit;

/** 監査の記録の結果。入金を作らずに終えた判断（{@code decision}）も {@code SUCCESS} として残す。 */
public enum AuditResult {

	SUCCESS,

	FAILURE

}
