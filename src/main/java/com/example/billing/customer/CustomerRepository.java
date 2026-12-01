package com.example.billing.customer;

import org.springframework.data.jpa.repository.JpaRepository;

/** 取引先の読み書き（Spring Data JPA の既定のメソッドだけを使う）。 */
public interface CustomerRepository extends JpaRepository<Customer, Long> {
}
