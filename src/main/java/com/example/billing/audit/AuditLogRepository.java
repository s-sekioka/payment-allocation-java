package com.example.billing.audit;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

/** 監査の記録を保存する。結果（成功・失敗）で絞って読むメソッドは、テストで記録を確かめるために使う。 */
public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

	List<AuditLog> findByResult(AuditResult result);

}
