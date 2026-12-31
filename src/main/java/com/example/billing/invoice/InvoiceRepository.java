package com.example.billing.invoice;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 請求の読み書き。行をロックして読む・取引先と一緒に読む・条件で絞って 1 ページ読む、のメソッドを持つ。 */
public interface InvoiceRepository extends JpaRepository<Invoice, Long>, JpaSpecificationExecutor<Invoice> {

	/**
	 * 請求の行を書き込みのためにロックして読む（MySQL では SELECT ... FOR UPDATE）。
	 * ロックはトランザクションが終わるまで続くので、トランザクションの中で呼ぶこと。
	 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select i from Invoice i where i.id = :id")
	Optional<Invoice> findByIdForUpdate(@Param("id") long id);

	/**
	 * 条件に当たる請求の1ページを、取引先と一緒に1本で読む（請求の一覧で、ID を先に選ばない検索に使う）。
	 * 取引先は請求1件に1つなので、結合しても行が増えず、LIMIT をそのまま SQL に掛けられる。
	 * EntityGraph は件数を数える SQL には付かない（数える SQL は請求の表だけを見る）。
	 */
	@Override
	@EntityGraph(attributePaths = "customer")
	Page<Invoice> findAll(Specification<Invoice> spec, Pageable pageable);

	/**
	 * ID で指した請求を、取引先と一緒に読む（請求の一覧で、先に選んだ1ページ分の請求の ID を渡す）。
	 * 取引先は請求1件に1つなので、結合しても行が増えない。
	 */
	@EntityGraph(attributePaths = "customer")
	List<Invoice> findWithCustomerByIdIn(Collection<Long> ids, Sort sort);

	/** 請求を1件、取引先と一緒に読む（請求の詳細で、取引先の名前を出すため）。 */
	@EntityGraph(attributePaths = "customer")
	Optional<Invoice> findWithCustomerById(long id);

}
