package kr.hhplus.be.server.coupon.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import kr.hhplus.be.server.coupon.dto.CouponValidationResponse;
import kr.hhplus.be.server.coupon.service.CouponService;

/**
 * ValidateCouponUseCase 단위 테스트
 *
 * 이 UseCase는 CouponService에 그대로 위임한다. 할인 계산은 CouponTest(도메인)와 CouponServiceTest가 검증한다.
 *
 * 과거에는 성공·최소 금액 미달·미보유·정률/정액 계산을 여기서도 "검증"했지만, 서비스를 mock으로 바꾸고 mock이 돌려준
 * 숫자를 다시 확인할 뿐이라 계산이 틀려도 통과했다. 정액 할인·최대 할인 상한은 실제로 아무 데서도 검증되지 않고 있었다.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("ValidateCouponUseCase 단위 테스트")
class ValidateCouponUseCaseTest {

        @Mock
        private CouponService couponService;

        @InjectMocks
        private ValidateCouponUseCase validateCouponUseCase;

        @Test
        @DisplayName("서비스에 같은 인자로 위임하고 그 결과를 그대로 돌려준다")
        void 서비스에_위임한다() {
                Long userId = 1L;
                Long couponId = 2L;
                BigDecimal orderAmount = new BigDecimal("150000");
                CouponValidationResponse validation = new CouponValidationResponse(
                                couponId, userId, true, new BigDecimal("15000"), new BigDecimal("135000"), null);
                when(couponService.validateAndCalculateDiscount(userId, couponId, orderAmount)).thenReturn(validation);

                CouponValidationResponse response = validateCouponUseCase.execute(userId, couponId, orderAmount);

                assertThat(response).isSameAs(validation);
                verify(couponService).validateAndCalculateDiscount(userId, couponId, orderAmount);
        }

        @Test
        @DisplayName("UseCase 단일 책임 검증 - execute 메서드만 존재한다")
        void UseCase_단일책임_검증() {
                // Given: UseCase 클래스 메서드 확인
                var methods = ValidateCouponUseCase.class.getDeclaredMethods();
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
        @DisplayName("ReadOnly 트랜잭션 확인 - @Transactional(readOnly=true)가 적용되어 있다")
        void ReadOnly트랜잭션_확인() {
                // Given: UseCase 클래스
                Class<ValidateCouponUseCase> clazz = ValidateCouponUseCase.class;

                // Then: @Transactional(readOnly=true) 어노테이션이 적용되어 있어야 함
                var transactional = clazz.getAnnotation(
                                org.springframework.transaction.annotation.Transactional.class);

                assertThat(transactional).isNotNull();
                assertThat(transactional.readOnly()).isTrue();
        }

        @Test
        @DisplayName("UseCase 어노테이션 확인 - @UseCase가 적용되어 있다")
        void UseCase_어노테이션_확인() {
                // Given: UseCase 클래스
                Class<ValidateCouponUseCase> clazz = ValidateCouponUseCase.class;

                // Then: @UseCase 어노테이션이 적용되어 있어야 함
                boolean hasUseCase = clazz.isAnnotationPresent(
                                kr.hhplus.be.server.common.annotation.UseCase.class);

                assertThat(hasUseCase).isTrue();
        }

        @Test
        @DisplayName("의존성 주입 확인 - CouponService만 의존한다")
        void 의존성주입_확인() {
                // Given: UseCase 필드 확인
                var fields = ValidateCouponUseCase.class.getDeclaredFields();
                var serviceFields = java.util.Arrays.stream(fields)
                                .filter(field -> !field.getName().contains("mockito")) // Mockito 필드 제외
                                .filter(field -> !field.getName().contains("Mock")) // Mock 필드 제외
                                .filter(field -> !field.getName().equals("log")) // Lombok @Slf4j 필드 제외
                                .filter(field -> !field.getType().equals(org.slf4j.Logger.class)) // Logger 타입 제외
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
                var executeMethod = ValidateCouponUseCase.class.getDeclaredMethod(
                                "execute", Long.class, Long.class, BigDecimal.class);

                // Then: 메서드 시그니처가 올바른지 확인
                assertThat(executeMethod.getReturnType()).isEqualTo(CouponValidationResponse.class);
                assertThat(executeMethod.getParameterTypes())
                                .containsExactly(Long.class, Long.class, BigDecimal.class);
        }
}
