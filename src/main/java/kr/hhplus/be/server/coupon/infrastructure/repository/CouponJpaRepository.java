package kr.hhplus.be.server.coupon.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import kr.hhplus.be.server.coupon.domain.Coupon;

/**
 * Coupon JPA Repository (Infrastructure Layer)
 */
public interface CouponJpaRepository extends JpaRepository<Coupon, Long> {

    /**
     * 발급 수량 원자적 증가: 총량 미만일 때만 1 늘리고, 바뀐 행 수를 반환한다 (1 = 성공, 0 = 소진 또는 없는 쿠폰)
     *
     * 동기 발급과 비동기 발급(컨슈머)이 모두 이 쿼리로 수량을 올린다.
     * DB의 발급 수량이 유일한 기준이 되므로 어느 경로로도 총량을 넘을 수 없다.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE Coupon c SET c.issuedQuantity = c.issuedQuantity + 1, c.updatedAt = :now "
            + "WHERE c.id = :couponId AND c.issuedQuantity < c.totalQuantity")
    int increaseIssuedQuantity(@Param("couponId") Long couponId, @Param("now") LocalDateTime now);

    /**
     * 발급 가능한 쿠폰 목록 조회
     * 만료되지 않고 수량이 남은 쿠폰만
     */
    @Query("""
            SELECT c FROM Coupon c
            WHERE c.expiredAt > :now
            AND c.issuedQuantity < c.totalQuantity
            ORDER BY c.createdAt DESC
            """)
    List<Coupon> findAvailableCoupons(@Param("now") LocalDateTime now);

    // 비관적 락 메서드 제거 - 분산락으로 대체
}
