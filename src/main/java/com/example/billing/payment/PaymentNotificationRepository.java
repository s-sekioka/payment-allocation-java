package com.example.billing.payment;

import java.util.Optional;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** 決済の通知の読み書き。決済サービスと通知の ID で探す・行をロックして読む・状態で絞って 1 ページ読む。 */
public interface PaymentNotificationRepository extends JpaRepository<PaymentNotification, Long> {

	Optional<PaymentNotification> findByProviderAndNotificationId(String provider, String notificationId);

	/** 担当者が同時に認める・退けるときに、1件ずつに並べる（MySQL では SELECT ... FOR UPDATE）。 */
	@Lock(LockModeType.PESSIMISTIC_WRITE)
	@Query("select n from PaymentNotification n where n.id = :id")
	Optional<PaymentNotification> findByIdForUpdate(@Param("id") long id);

	/** 状態で絞って ID の順に1ページ（索引は V4 の (status, id)。並べ替えずに索引の順で読める）。 */
	Page<PaymentNotification> findByStatusOrderById(NotificationStatus status, Pageable pageable);

}
