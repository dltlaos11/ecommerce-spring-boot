package kr.hhplus.be.server.coupon.application;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import lombok.RequiredArgsConstructor;

/**
 * 선착순 쿠폰 재고를 DB에서 Redis로 적재 (관리자)
 *
 * 재고 키가 없을 때만 적재한다(SET NX). 운영 중인 카운터를 덮어쓰면 처리 중인 요청 수만큼 재고가 늘어난다.
 */
@UseCase
@RequiredArgsConstructor
public class InitializeCouponStockUseCase {

    private final RedisCouponService redisCouponService;

    /**
     * @return 이번에 새로 적재했으면 true, 이미 적재돼 있었으면 false
     */
    public boolean execute(Long couponId) {
        return redisCouponService.initializeCouponStock(couponId);
    }
}
