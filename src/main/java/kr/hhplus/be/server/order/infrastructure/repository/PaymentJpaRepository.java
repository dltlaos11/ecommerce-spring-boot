package kr.hhplus.be.server.order.infrastructure.repository;


import org.springframework.data.jpa.repository.JpaRepository;

import kr.hhplus.be.server.order.domain.Payment;

/**
 * Payment JPA Repository (Infrastructure Layer)
 */
public interface PaymentJpaRepository extends JpaRepository<Payment, Long> {
}