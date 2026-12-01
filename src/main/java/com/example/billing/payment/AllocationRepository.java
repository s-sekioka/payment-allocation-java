package com.example.billing.payment;

import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 消し込みの読み書き。請求の検索では、1 ページ分の請求の消し込みを、入金と一緒に 1 本の SQL で読む。 */
public interface AllocationRepository extends JpaRepository<Allocation, Long> {

	/**
	 * 複数の請求の消し込みを、入金と一緒に 1 本の SQL で読む（請求の検索で、1ページ分の請求の ID を渡す）。
	 * 請求ごとに読むと、請求の数だけ SQL が増える（N+1）。並びは消し込みの ID の順（当てた順）。
	 */
	@Query("select a from Allocation a join fetch a.payment where a.invoice.id in :invoiceIds order by a.id")
	List<Allocation> findWithPaymentByInvoiceIdIn(@Param("invoiceIds") Collection<Long> invoiceIds);

}
