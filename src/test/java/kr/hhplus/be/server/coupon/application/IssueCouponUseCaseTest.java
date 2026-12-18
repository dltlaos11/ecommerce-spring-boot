package kr.hhplus.be.server.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.coupon.dto.IssuedCouponResponse;
import kr.hhplus.be.server.coupon.exception.CouponAlreadyIssuedException;
import kr.hhplus.be.server.coupon.exception.CouponExhaustedException;
import kr.hhplus.be.server.coupon.service.CouponService;

/**
 * IssueCouponUseCase 단위 테스트
 *
 * 이 UseCase의 일은 "발급(여러 쓰기)을 한 트랜잭션으로 묶는 것"이다. 발급 규칙(중복·소진·만료)은 CouponServiceTest가,
 * 선착순 동시성은 통합 테스트가 검증한다. 여기서는 트랜잭션 매니저를 mock으로 두고 커밋/롤백이 맞게 일어나는지 본다.
 *
 * 과거에는 "선착순 처리여야 한다"는 테스트가 있었지만, 첫 번째 호출은 성공·두 번째는 소진으로 mock을 설정하고
 * 그대로 확인할 뿐이라 선착순과는 무관했다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("IssueCouponUseCase 단위 테스트")
class IssueCouponUseCaseTest {

    private static final Long COUPON_ID = 1L;
    private static final Long USER_ID = 1L;

    @Mock
    private CouponService couponService;

    @Mock
    private PlatformTransactionManager transactionManager;

    private IssueCouponUseCase issueCouponUseCase;

    @BeforeEach
    void setUp() {
        issueCouponUseCase = new IssueCouponUseCase(couponService, new TransactionTemplate(transactionManager));
    }

    @Test
    @DisplayName("발급에 성공하면 트랜잭션을 커밋하고 서비스의 결과를 돌려준다")
    void 발급_성공_시_커밋() {
        IssuedCouponResponse issued = new IssuedCouponResponse(
                123L, COUPON_ID, USER_ID, "신규 가입 쿠폰", "FIXED",
                new BigDecimal("5000"), new BigDecimal("5000"), new BigDecimal("30000"),
                LocalDateTime.now().plusDays(30), LocalDateTime.now(), "AVAILABLE");
        when(couponService.issueCoupon(COUPON_ID, USER_ID)).thenReturn(issued);

        IssuedCouponResponse response = issueCouponUseCase.execute(new IssueCouponCommand(COUPON_ID, USER_ID));

        assertThat(response).isSameAs(issued);
        verify(transactionManager).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    @DisplayName("중복 발급이면 트랜잭션을 롤백하고 예외를 그대로 전한다")
    void 중복_발급_시_롤백() {
        when(couponService.issueCoupon(COUPON_ID, USER_ID))
                .thenThrow(new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED));

        assertThatThrownBy(() -> issueCouponUseCase.execute(new IssueCouponCommand(COUPON_ID, USER_ID)))
                .isInstanceOf(CouponAlreadyIssuedException.class);

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }

    @Test
    @DisplayName("쿠폰이 소진됐으면 트랜잭션을 롤백하고 예외를 그대로 전한다")
    void 소진_시_롤백() {
        when(couponService.issueCoupon(COUPON_ID, USER_ID))
                .thenThrow(new CouponExhaustedException(ErrorCode.COUPON_EXHAUSTED));

        assertThatThrownBy(() -> issueCouponUseCase.execute(new IssueCouponCommand(COUPON_ID, USER_ID)))
                .isInstanceOf(CouponExhaustedException.class);

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
    }
}
