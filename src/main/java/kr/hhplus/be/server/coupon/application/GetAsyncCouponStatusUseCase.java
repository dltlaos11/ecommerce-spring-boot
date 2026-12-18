package kr.hhplus.be.server.coupon.application;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import lombok.RequiredArgsConstructor;

/**
 * 비동기 쿠폰 발급 상태 조회 (요청 상태 폴링, Redis 재고)
 *
 * 둘 다 Redis만 읽어 DB 트랜잭션이 없다.
 */
@UseCase
@RequiredArgsConstructor
public class GetAsyncCouponStatusUseCase {

    private final RedisCouponService redisCouponService;

    public AsyncCouponIssueResponse executeGetRequestStatus(String requestId) {
        return redisCouponService.getRequestStatus(requestId);
    }

    /**
     * @return Redis 재고, 아직 적재 전이면 null
     */
    public Integer executeGetStock(Long couponId) {
        return redisCouponService.getCurrentStock(couponId);
    }
}
