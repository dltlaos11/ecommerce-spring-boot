package kr.hhplus.be.server.order.infrastructure.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;

import kr.hhplus.be.server.order.domain.Order;

/**
 * Order JPA Repository (Infrastructure Layer)
 */
public interface OrderJpaRepository extends JpaRepository<Order, Long> {

    /**
     * 사용자별 주문 목록 조회 (최신순)
     */
    List<Order> findByUserIdOrderByCreatedAtDesc(Long userId);
}