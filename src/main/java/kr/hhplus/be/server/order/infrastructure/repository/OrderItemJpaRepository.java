package kr.hhplus.be.server.order.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.domain.Pageable;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import kr.hhplus.be.server.order.domain.OrderItem;
import kr.hhplus.be.server.order.repository.ProductSalesSummary;

/**
 * OrderItem JPA Repository (Infrastructure Layer)
 */
public interface OrderItemJpaRepository extends JpaRepository<OrderItem, Long> {

    /**
     * 주문별 항목 목록 조회
     * Repository 2번 호출
     */
    List<OrderItem> findByOrderId(Long orderId);

    /**
     * 상품별 주문 항목 조회 (통계용)
     */
    List<OrderItem> findByProductId(Long productId);

    /**
     * 주문 ID로 모든 항목 삭제
     */
    void deleteByOrderId(Long orderId);

    /**
     * 복잡한 쿼리 (이런 것만 Repository 테스트 작성)
     * 인기 상품 통계용 - 주문 ID 목록으로 조회
     */
    @Query("SELECT oi FROM OrderItem oi WHERE oi.orderId IN :orderIds ORDER BY oi.orderId, oi.id")
    List<OrderItem> findByOrderIdIn(@Param("orderIds") List<Long> orderIds);

    /**
     * 기간 조건에 쓸 수 있는 인덱스는 idx_order_items_created_product (created_at, product_id)다.
     * 실제로 쓸지는 옵티마이저가 데이터량을 보고 정한다. 행이 70개일 때는 product_id 인덱스 전체 스캔을 골랐다
     * (EXPLAIN 확인). 대량 데이터에서의 계획은 부하 테스트 때 확인한다.
     * 같은 판매량이면 상품 ID 순으로 순위를 고정한다.
     */
    @Query("""
            SELECT new kr.hhplus.be.server.order.repository.ProductSalesSummary(
                oi.productId, MAX(oi.productName), MAX(oi.productPrice), SUM(oi.quantity), SUM(oi.subtotal))
            FROM OrderItem oi
            WHERE oi.createdAt >= :since
            GROUP BY oi.productId
            ORDER BY SUM(oi.quantity) DESC, oi.productId ASC
            """)
    List<ProductSalesSummary> findTopSellingSince(@Param("since") LocalDateTime since, Pageable pageable);
}
