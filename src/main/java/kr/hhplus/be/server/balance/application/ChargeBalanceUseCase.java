package kr.hhplus.be.server.balance.application;

import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.balance.dto.ChargeBalanceResponse;
import kr.hhplus.be.server.balance.service.BalanceService;
import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.common.lock.DistributedLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 잔액 충전 UseCase - 단일 비즈니스 요구사항만 처리
 *
 * 하나의 구체적인 요구사항: "사용자가 잔액을 충전한다"
 *
 * 실행 순서: 분산락 획득(AOP) → 트랜잭션 시작(BalanceService) → 커밋 → 락 해제
 * 락 키는 ChargeBalanceCommand(메서드 인자)가 제공한다 - 싱글톤 상태 없음
 */
@Slf4j
@UseCase
@RequiredArgsConstructor
public class ChargeBalanceUseCase {

    private final BalanceService balanceService;
    private final TransactionTemplate transactionTemplate;

    /**
     * 분산락 획득(Aspect) → 트랜잭션(잔액 UPDATE + 이력 저장) → 커밋 → 락 해제
     */
    @DistributedLock(waitTime = 3000)
    public ChargeBalanceResponse execute(ChargeBalanceCommand command) {
        return transactionTemplate.execute(status ->
                balanceService.chargeBalance(command.userId(), command.amount()));
    }
}
