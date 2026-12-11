package kr.hhplus.be.server.balance.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.balance.dto.ChargeBalanceResponse;
import kr.hhplus.be.server.balance.exception.InvalidChargeAmountException;
import kr.hhplus.be.server.balance.service.BalanceService;
import kr.hhplus.be.server.common.exception.ErrorCode;

/**
 * ChargeBalanceUseCase 단위 테스트
 *
 * 이 UseCase의 일은 "충전(잔액 + 이력 저장)을 한 트랜잭션으로 묶는 것"이다. 충전 규칙은 UserBalanceTest·BalanceServiceTest가,
 * 동시 충전은 통합 테스트가 검증한다. 여기서는 트랜잭션 매니저를 mock으로 두고 커밋/롤백이 맞게 일어나는지 본다.
 * 락·트랜잭션 배치 규칙(분산락 메서드에 @Transactional 금지 등)은 ArchitectureTest가 강제한다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ChargeBalanceUseCase 단위 테스트")
class ChargeBalanceUseCaseTest {

    private static final Long USER_ID = 1L;

    @Mock
    private BalanceService balanceService;

    @Mock
    private PlatformTransactionManager transactionManager;

    private ChargeBalanceUseCase chargeBalanceUseCase;

    @BeforeEach
    void setUp() {
        chargeBalanceUseCase = new ChargeBalanceUseCase(balanceService, new TransactionTemplate(transactionManager));
    }

    @Test
    @DisplayName("충전에 성공하면 트랜잭션을 커밋하고 서비스의 결과를 돌려준다")
    void 충전_성공_시_커밋() {
        BigDecimal amount = new BigDecimal("50000");
        ChargeBalanceResponse charged = new ChargeBalanceResponse(
                USER_ID, new BigDecimal("20000"), amount, new BigDecimal("70000"), "TXN_TEST_123");
        when(balanceService.chargeBalance(USER_ID, amount)).thenReturn(charged);

        ChargeBalanceResponse response = chargeBalanceUseCase.execute(new ChargeBalanceCommand(USER_ID, amount));

        assertThat(response).isSameAs(charged);
        verify(transactionManager).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    @DisplayName("충전 규칙에 어긋나면 트랜잭션을 롤백하고 예외를 그대로 전한다")
    void 충전_실패_시_롤백() {
        BigDecimal invalidAmount = new BigDecimal("500");
        when(balanceService.chargeBalance(USER_ID, invalidAmount))
                .thenThrow(new InvalidChargeAmountException(ErrorCode.INVALID_CHARGE_AMOUNT));

        assertThatThrownBy(() -> chargeBalanceUseCase.execute(new ChargeBalanceCommand(USER_ID, invalidAmount)))
                .isInstanceOf(InvalidChargeAmountException.class);

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }
}
