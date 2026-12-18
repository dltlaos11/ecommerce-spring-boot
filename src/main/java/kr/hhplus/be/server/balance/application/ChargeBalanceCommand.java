package kr.hhplus.be.server.balance.application;

import java.math.BigDecimal;

import kr.hhplus.be.server.common.lock.LockKeys;
import kr.hhplus.be.server.common.lock.Lockable;

/**
 * 잔액 충전 커맨드
 *
 * 락 키를 커맨드(메서드 인자)가 직접 제공하는 무상태 방식
 *
 * 키는 "충전 기능"이 아니라 "사용자 잔액"이라는 자원 기준이다.
 * 잔액은 주문 결제도 바꾸므로, 충전과 주문이 같은 사용자 키를 잡아야 서로를 막는다.
 * (과거에는 충전 전용 키 balance:charge:{userId}를 써서 주문 결제와 겹쳐도 막지 못했다)
 */
public record ChargeBalanceCommand(Long userId, BigDecimal amount) implements Lockable {

    @Override
    public String getLockKey() {
        return LockKeys.user(userId);
    }
}
