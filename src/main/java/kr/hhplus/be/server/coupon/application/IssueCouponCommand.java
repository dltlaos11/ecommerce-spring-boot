package kr.hhplus.be.server.coupon.application;

import kr.hhplus.be.server.common.lock.LockKeys;
import kr.hhplus.be.server.common.lock.Lockable;

/**
 * 쿠폰 발급 커맨드
 *
 * 락 키를 커맨드(메서드 인자)가 직접 제공하는 무상태 방식
 * - 싱글톤 빈에 상태를 저장하지 않으므로 동시 요청 간 간섭이 없다
 */
public record IssueCouponCommand(Long couponId, Long userId) implements Lockable {

    @Override
    public String getLockKey() {
        // 쿠폰 발급은 쿠폰별 전체 발급 수량을 제어해야 하므로 쿠폰 ID 기준
        return LockKeys.couponIssue(couponId);
    }
}
