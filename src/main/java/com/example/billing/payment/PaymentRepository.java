package com.example.billing.payment;

import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;

/** 入金の読み書き。通知から作った入金を、その通知で探せる。 */
public interface PaymentRepository extends JpaRepository<Payment, Long> {

	Optional<Payment> findByNotification(PaymentNotification notification);

}
