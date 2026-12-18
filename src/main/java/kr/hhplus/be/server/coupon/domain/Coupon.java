package kr.hhplus.be.server.coupon.domain;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;

import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;

import jakarta.persistence.*;
import kr.hhplus.be.server.common.exception.BusinessException;
import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.coupon.exception.CouponExhaustedException;
import kr.hhplus.be.server.coupon.exception.CouponExpiredException;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Entity + Domain 통합
 */
@Entity
@Table(name = "coupons", indexes = {
        @Index(name = "idx_coupons_availability", columnList = "expired_at, issued_quantity, total_quantity")
})
@EntityListeners(AuditingEntityListener.class)
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Coupon {
    
    private static final BigDecimal PERCENTAGE_DIVISOR = new BigDecimal("100");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "name", nullable = false)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(name = "discount_type", nullable = false)
    private DiscountType discountType;

    @Column(name = "discount_value", precision = 10, scale = 2, nullable = false)
    private BigDecimal discountValue;

    @Column(name = "total_quantity", nullable = false)
    private Integer totalQuantity;

    @Column(name = "issued_quantity", nullable = false)
    private Integer issuedQuantity = 0;

    @Column(name = "max_discount_amount", precision = 10, scale = 2)
    private BigDecimal maxDiscountAmount;

    @Column(name = "minimum_order_amount", precision = 10, scale = 2)
    private BigDecimal minimumOrderAmount = BigDecimal.ZERO;

    @Column(name = "expired_at")
    private LocalDateTime expiredAt;

    /**
     * 발급 방식. 쿠폰 하나는 한 경로로만 발급한다.
     * 과거에는 같은 쿠폰을 동기·비동기 양쪽에서 발급할 수 있었다. 동기 경로는 Redis의 "발급받은 사람" 목록을 모르므로,
     * 동기로 받은 사용자가 비동기로 다시 요청하면 Redis 재고만 줄고 돌아오지 않았다(실측: 실제 남은 199, Redis 198).
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "issue_type", nullable = false, length = 20)
    private IssueType issueType = IssueType.SYNC;

    @CreatedDate
    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @LastModifiedDate
    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;

    /**
     * 발급 방식
     * - SYNC: 요청 즉시 DB에 발급하고 결과를 응답 (요청이 몰리지 않는 쿠폰)
     * - ASYNC: Redis에서 선착순을 판정하고 Kafka 컨슈머가 DB에 저장 (순간 폭주가 예상되는 선착순 쿠폰)
     */
    public enum IssueType {
        SYNC, ASYNC
    }

    /**
     * 할인 타입 enum
     */
    public enum DiscountType {
        FIXED("정액 할인"),
        PERCENTAGE("정률 할인");

        private final String description;

        DiscountType(String description) {
            this.description = description;
        }

        public String getDescription() {
            return description;
        }
    }

    // 생성자

    /**
     * 새 쿠폰 생성용 생성자
     */
    public Coupon(String name, DiscountType discountType, BigDecimal discountValue,
            Integer totalQuantity, BigDecimal maxDiscountAmount,
            BigDecimal minimumOrderAmount, LocalDateTime expiredAt) {
        this(name, discountType, discountValue, totalQuantity, maxDiscountAmount, minimumOrderAmount, expiredAt,
                IssueType.SYNC);
    }

    public Coupon(String name, DiscountType discountType, BigDecimal discountValue,
            Integer totalQuantity, BigDecimal maxDiscountAmount,
            BigDecimal minimumOrderAmount, LocalDateTime expiredAt, IssueType issueType) {
        this.issueType = issueType;
        this.name = name;
        this.discountType = discountType;
        this.discountValue = discountValue;
        this.totalQuantity = totalQuantity;
        this.issuedQuantity = 0;
        this.maxDiscountAmount = maxDiscountAmount;
        this.minimumOrderAmount = minimumOrderAmount != null ? minimumOrderAmount : BigDecimal.ZERO;
        this.expiredAt = expiredAt;
    }

    // 비즈니스 로직 (기존 Domain 로직 그대로)

    /**
     * 쿠폰 사용 가능 여부 확인
     */
    public void validateUsable(BigDecimal orderAmount) {
        if (isExpired()) {
            throw new CouponExpiredException(ErrorCode.COUPON_EXPIRED);
        }

        if (orderAmount.compareTo(minimumOrderAmount) < 0) {
            throw new BusinessException(ErrorCode.MINIMUM_ORDER_AMOUNT_NOT_MET,
                    String.format("최소 주문 금액 %s원 이상이어야 합니다.", minimumOrderAmount));
        }
    }

    /**
     * 요청한 발급 경로가 이 쿠폰의 발급 방식과 같은지 확인한다
     */
    public void validateIssueType(IssueType requested) {
        if (this.issueType != requested) {
            throw new BusinessException(ErrorCode.COUPON_ISSUE_TYPE_MISMATCH, String.format(
                    "쿠폰 %d은(는) %s 발급 전용입니다.", id, issueType == IssueType.ASYNC ? "비동기(선착순)" : "동기"));
        }
    }

    /**
     * 할인 금액 계산
     */
    public BigDecimal calculateDiscountAmount(BigDecimal orderAmount) {
        validateUsable(orderAmount);

        BigDecimal discountAmount;

        if (discountType == DiscountType.FIXED) {
            // 정액 할인
            discountAmount = discountValue;
        } else {
            // 정률 할인 (퍼센트)
            // 금액은 소수 둘째 자리로 맞추고 버린다 (과거에는 scale이 4가 되어 22500.0000처럼 응답했다)
            discountAmount = orderAmount.multiply(discountValue).divide(PERCENTAGE_DIVISOR, 2, RoundingMode.DOWN);
        }

        // 최대 할인 금액 제한
        if (maxDiscountAmount != null && discountAmount.compareTo(maxDiscountAmount) > 0) {
            discountAmount = maxDiscountAmount;
        }

        // 주문 금액보다 클 수는 없음
        if (discountAmount.compareTo(orderAmount) > 0) {
            discountAmount = orderAmount;
        }

        return discountAmount;
    }

    /**
     * 만료 여부 확인
     */
    public boolean isExpired() {
        return expiredAt != null && LocalDateTime.now().isAfter(expiredAt);
    }

    /**
     * 소진 여부 확인
     */
    public boolean isExhausted() {
        return issuedQuantity >= totalQuantity;
    }

    /**
     * 남은 수량
     */
    public Integer getRemainingQuantity() {
        return totalQuantity - issuedQuantity;
    }

    /**
     * 발급 가능 여부
     */
    public boolean isAvailable() {
        return !isExpired() && !isExhausted();
    }

    @Override
    public String toString() {
        return String.format("Coupon{id=%d, name='%s', type=%s, issued=%d/%d}",
                id, name, discountType, issuedQuantity, totalQuantity);
    }

    // ======================== 테스트 전용 메서드들만 유지 ========================

    /**
     * 테스트 전용 setter 메서드들
     * 
     * @deprecated 테스트에서만 사용
     */
    @Deprecated
    public void setIdForTest(Long id) {
        this.id = id;
    }

    @Deprecated
    public void setIssuedQuantityForTest(Integer issuedQuantity) {
        this.issuedQuantity = issuedQuantity;
    }

    @Deprecated
    public void setCreatedAtForTest(LocalDateTime createdAt) {
        this.createdAt = createdAt;
    }

    @Deprecated
    public void setUpdatedAtForTest(LocalDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }

    @Deprecated
    public void setMaxDiscountAmountForTest(BigDecimal maxDiscountAmount) {
        this.maxDiscountAmount = maxDiscountAmount;
    }

    @Deprecated
    public void setMinimumOrderAmountForTest(BigDecimal minimumOrderAmount) {
        this.minimumOrderAmount = minimumOrderAmount;
    }
}