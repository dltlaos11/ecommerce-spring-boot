package kr.hhplus.be.server.coupon.application;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueRequest;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import lombok.RequiredArgsConstructor;

/**
 * 선착순 쿠폰 비동기 발급 요청
 *
 * Redis에서 선착순을 판정하고(SADD·DECR) Kafka로 발급 이벤트를 보낸다. DB 저장은 컨슈머가 한다.
 * DB 트랜잭션과 분산락이 없다: 판정 자체가 Redis 원자 연산이고, 발행 실패 시 Redis를 되돌리고 503을 준다.
 */
@UseCase
@RequiredArgsConstructor
public class RequestAsyncCouponIssueUseCase {

    private final RedisCouponService redisCouponService;

    public AsyncCouponIssueResponse execute(AsyncCouponIssueRequest request) {
        return redisCouponService.requestCouponIssueAsync(request);
    }
}
