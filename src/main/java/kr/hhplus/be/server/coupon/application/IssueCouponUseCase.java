package kr.hhplus.be.server.coupon.application;

import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.common.lock.DistributedLock;
import kr.hhplus.be.server.coupon.dto.IssuedCouponResponse;
import kr.hhplus.be.server.coupon.service.CouponService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 쿠폰 발급 UseCase - 단일 비즈니스 요구사항만 처리
 *
 * 하나의 구체적인 요구사항: "사용자가 선착순 쿠폰을 발급받는다"
 *
 * 실행 순서: 분산락 획득(AOP) → 트랜잭션 시작(CouponService) → 커밋 → 락 해제
 * 락 키는 IssueCouponCommand(메서드 인자)가 제공한다 - 싱글톤 상태 없음
 */
@Slf4j
@UseCase
@RequiredArgsConstructor
public class IssueCouponUseCase {

    private final CouponService couponService;
    private final TransactionTemplate transactionTemplate;

    /**
     * 쿠폰 발급 유스케이스 실행
     *
     * 분산락 획득(Aspect) → 트랜잭션(발급 수량 UPDATE + 사용자 쿠폰 저장) → 커밋 → 락 해제
     */
    @DistributedLock(waitTime = 3000)
    public IssuedCouponResponse execute(IssueCouponCommand command) {
        log.info("쿠폰 발급 유스케이스 실행: couponId = {}, userId = {}",
                command.couponId(), command.userId());

        return transactionTemplate.execute(status ->
                couponService.issueCoupon(command.couponId(), command.userId()));
    }
}