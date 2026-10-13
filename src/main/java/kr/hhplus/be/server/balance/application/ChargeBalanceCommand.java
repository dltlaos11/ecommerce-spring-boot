package kr.hhplus.be.server.balance.application;

import java.math.BigDecimal;

import kr.hhplus.be.server.common.lock.Lockable;

/**
 * 잔액 충전 커맨드
 *
 * 락 키를 커맨드(메서드 인자)가 직접 제공하는 무상태 방식
 * - 잔액 충전은 사용자별로 직렬화하면 되므로 사용자 ID 기준
 */
public record ChargeBalanceCommand(Long userId, BigDecimal amount) implements Lockable {

    @Override
    public String getLockKey() {
        return "ecommerce:balance:charge:" + userId;
    }
}
