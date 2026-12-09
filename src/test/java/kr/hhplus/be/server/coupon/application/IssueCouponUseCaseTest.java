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

    @Test
    @DisplayName("UseCase 단일 책임 검증 - execute 메서드만 존재한다")
    void UseCase_단일책임_검증() {
        // Given: UseCase 클래스 메서드 확인
        var methods = IssueCouponUseCase.class.getDeclaredMethods();
        var publicMethods = java.util.Arrays.stream(methods)
                .filter(method -> java.lang.reflect.Modifier.isPublic(method.getModifiers()))
                .filter(method -> !method.getName().equals("equals"))
                .filter(method -> !method.getName().equals("hashCode"))
                .filter(method -> !method.getName().equals("toString"))
                .toList();

        // Then: execute 메서드만 존재해야 함 (단일 책임)
        assertThat(publicMethods).hasSize(1);
        assertThat(publicMethods.get(0).getName()).isEqualTo("execute");
    }

    @Test
    @DisplayName("트랜잭션 경계 확인 - 트랜잭션은 UseCase가 아닌 Service에 있다")
    void 트랜잭션_경계_확인() throws NoSuchMethodException {
        // UseCase에도 @Transactional은 없다 (메서드 전체가 아니라 쓰기 블록만 TransactionTemplate으로)
        boolean useCaseHasTransactional = IssueCouponUseCase.class.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class);
        assertThat(useCaseHasTransactional).isFalse();

        // 트랜잭션 경계는 CouponService.issueCoupon (여러 쓰기의 원자적 단위)
        var issueCouponMethod = CouponService.class.getDeclaredMethod(
                "issueCoupon", Long.class, Long.class);
        boolean serviceHasTransactional = issueCouponMethod.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class);
        // 서비스는 트랜잭션을 선언하지 않는다. 트랜잭션은 UseCase가 TransactionTemplate으로 쓰기만 감싼다
        assertThat(serviceHasTransactional).isFalse();

        // 분산락은 UseCase.execute에 적용 (트랜잭션보다 바깥)
        var executeMethod = IssueCouponUseCase.class.getDeclaredMethod(
                "execute", IssueCouponCommand.class);
        boolean hasDistributedLock = executeMethod.isAnnotationPresent(
                kr.hhplus.be.server.common.lock.DistributedLock.class);
        assertThat(hasDistributedLock).isTrue();
    }

    @Test
    @DisplayName("UseCase 어노테이션 확인 - @UseCase가 적용되어 있다")
    void UseCase_어노테이션_확인() {
        // Given: UseCase 클래스
        Class<IssueCouponUseCase> clazz = IssueCouponUseCase.class;

        // Then: @UseCase 어노테이션이 적용되어 있어야 함
        boolean hasUseCase = clazz.isAnnotationPresent(
                kr.hhplus.be.server.common.annotation.UseCase.class);

        assertThat(hasUseCase).isTrue();
    }

    @Test
    @DisplayName("의존성 주입 확인 - CouponService만 의존한다")
    void 의존성주입_확인() {
        // Given: UseCase 필드 확인
        var fields = IssueCouponUseCase.class.getDeclaredFields();
        var serviceFields = java.util.Arrays.stream(fields)
                .filter(field -> !field.getName().contains("mockito")) // Mockito 필드 제외
                .filter(field -> !field.getName().contains("Mock")) // Mock 필드 제외
                .filter(field -> !field.getName().equals("log")) // Lombok @Slf4j 필드 제외
                .filter(field -> !field.getType().equals(org.slf4j.Logger.class)) // Logger 타입 제외
                // 트랜잭션 경계 도구(인프라)는 서비스 의존이 아니므로 제외
                .filter(field -> !field.getType().equals(org.springframework.transaction.support.TransactionTemplate.class))
                .toList();

        // Then: CouponService 하나만 의존해야 함 (log 필드 제외)
        assertThat(serviceFields).hasSize(1);
        assertThat(serviceFields.get(0).getType()).isEqualTo(CouponService.class);
        assertThat(serviceFields.get(0).getName()).isEqualTo("couponService");
    }

    @Test
    @DisplayName("메서드 파라미터 검증 - execute가 올바른 파라미터를 받는다")
    void 메서드파라미터_검증() throws NoSuchMethodException {
        // Given: 메서드 시그니처 확인
        var executeMethod = IssueCouponUseCase.class.getDeclaredMethod("execute", IssueCouponCommand.class);

        // Then: 메서드 시그니처가 올바른지 확인 (락 키를 제공하는 커맨드를 받는다)
        assertThat(executeMethod.getReturnType()).isEqualTo(IssuedCouponResponse.class);
        assertThat(executeMethod.getParameterTypes()).containsExactly(IssueCouponCommand.class);
    }
}
