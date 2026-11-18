// UserCoupon Infrastructure JPA Repository
package kr.hhplus.be.server.coupon.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import kr.hhplus.be.server.coupon.domain.UserCoupon;

/**
 * UserCoupon JPA Repository (Infrastructure Layer)
 */
public interface UserCouponJpaRepository extends JpaRepository<UserCoupon, Long> {

    /**
     * 쿠폰 원자적 사용 처리: 사용 가능 상태일 때만 사용 완료로 바꾸고, 바뀐 행 수를 반환한다
     * (1 = 성공, 0 = 이미 사용·만료됐거나 보유하지 않은 쿠폰)
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE UserCoupon uc SET uc.status = :used, uc.usedAt = :now, uc.updatedAt = :now "
            + "WHERE uc.userId = :userId AND uc.couponId = :couponId AND uc.status = :available")
    int markUsed(@Param("userId") Long userId,
            @Param("couponId") Long couponId,
            @Param("used") UserCoupon.CouponStatus used,
            @Param("available") UserCoupon.CouponStatus available,
            @Param("now") LocalDateTime now);

    /**
     * 사용자별 쿠폰 목록 조회
     */
    List<UserCoupon> findByUserId(Long userId);

    /**
     * 사용자별 특정 쿠폰 보유 여부 확인 (중복 발급 방지용)
     */
    Optional<UserCoupon> findByUserIdAndCouponId(Long userId, Long couponId);

    /**
     * 사용자별 특정 쿠폰 보유 여부 확인 (중복 발급 방지용 - Boolean)
     */
    boolean existsByUserIdAndCouponId(Long userId, Long couponId);

    /**
     * 사용자별 사용 가능한 쿠폰 목록 조회
     */
    @Query("SELECT uc FROM UserCoupon uc WHERE uc.userId = :userId AND uc.status = 'AVAILABLE'")
    List<UserCoupon> findAvailableCouponsByUserId(@Param("userId") Long userId);
}