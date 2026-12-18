package kr.hhplus.be.server.product.infrastructure.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import kr.hhplus.be.server.product.domain.Product; // ✅ 통합된 Entity+Domain

/**
 * ✅ Entity-Domain 통합 버전 JPA Repository
 */
public interface ProductJpaRepository extends JpaRepository<Product, Long> {

    /**
     * 재고 원자적 차감: 재고가 충분할 때만 줄이고, 바뀐 행 수를 반환한다 (1 = 성공, 0 = 재고 부족 또는 없는 상품)
     *
     * "읽고 → 계산하고 → 저장"하면 그 사이에 다른 트랜잭션이 끼어들어 차감이 사라질 수 있다.
     * 계산을 DB에 맡기면 DB가 행 단위로 직렬화하므로, 분산락이 빠지거나 잘못돼도 재고가 틀어지지 않는다.
     * (Redis의 DECR 반환값으로 판단하는 것과 같은 원리)
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Product p SET p.stockQuantity = p.stockQuantity - :quantity, p.updatedAt = :now "
            + "WHERE p.id = :productId AND p.stockQuantity >= :quantity")
    int decreaseStock(@Param("productId") Long productId,
            @Param("quantity") int quantity,
            @Param("now") LocalDateTime now);

    /**
     * 상품명 검색 (부분 일치)
     */
    List<Product> findByNameContainingIgnoreCase(String name);

    /**
     * 가격 범위 검색
     */
    List<Product> findByPriceBetween(BigDecimal minPrice, BigDecimal maxPrice);

    /**
     * 재고가 있는 상품만 조회
     */
    List<Product> findByStockQuantityGreaterThan(Integer quantity);
}