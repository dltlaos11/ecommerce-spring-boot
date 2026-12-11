package kr.hhplus.be.server.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertAll;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.dto.AsyncIssueResult;
import kr.hhplus.be.server.coupon.dto.AvailableCouponResponse;
import kr.hhplus.be.server.coupon.dto.CouponValidationResponse;
import kr.hhplus.be.server.coupon.dto.IssuedCouponResponse;
import kr.hhplus.be.server.coupon.dto.UserCouponResponse;
import kr.hhplus.be.server.coupon.exception.CouponAlreadyIssuedException;
import kr.hhplus.be.server.coupon.exception.CouponNotFoundException;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;

/**
 * CouponService 단위 테스트
 * 
 * 테스트 전략:
 * - Mock을 활용한 외부 의존성 격리
 * - 비즈니스 규칙 검증 (중복 발급 방지, 만료일, 수량 제한)
 * - 할인 금액 계산 로직 검증
 * - 쿠폰 상태 관리 테스트
 * 
 * 테스트 범위:
 * - 쿠폰 발급/조회/검증
 * - 도메인 로직 검증
 * - DTO 변환 로직
 * - 예외 처리 시나리오
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CouponService 단위 테스트 (STEP05)")
class CouponServiceTest {

        @Mock
        private CouponRepository couponRepository;

        @Mock
        private UserCouponRepository userCouponRepository;

        @InjectMocks
        private CouponService couponService;

        @Test
        @DisplayName("발급 가능한 쿠폰 목록 조회 성공")
        void 발급가능한쿠폰목록조회_성공() {
                // Given
                List<Coupon> mockCoupons = List.of(
                                createTestCoupon(1L, "신규 가입 쿠폰", Coupon.DiscountType.FIXED, "5000", 100, 10),
                                createTestCoupon(2L, "VIP 할인 쿠폰", Coupon.DiscountType.PERCENTAGE, "10", 50, 5));

                when(couponRepository.findAvailableCoupons()).thenReturn(mockCoupons);

                // When
                List<AvailableCouponResponse> responses = couponService.getAvailableCoupons();

                // Then
                assertThat(responses).hasSize(2);
                assertThat(responses)
                                .extracting(AvailableCouponResponse::name)
                                .containsExactly("신규 가입 쿠폰", "VIP 할인 쿠폰");

                verify(couponRepository).findAvailableCoupons();
        }

        @Test
        @DisplayName("쿠폰 발급 성공 - 발급 수량을 원자적으로 늘리고 사용자 쿠폰을 저장한다")
        void 쿠폰발급_성공() {
                // Given
                Long couponId = 1L;
                Long userId = 1L;
                Coupon coupon = createTestCoupon(couponId, "신규 가입 쿠폰", Coupon.DiscountType.FIXED, "5000", 100, 10);

                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));
                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.empty());
                when(couponRepository.increaseIssuedQuantity(couponId)).thenReturn(true);
                when(userCouponRepository.save(any(UserCoupon.class)))
                                .thenReturn(createTestUserCoupon(1L, userId, couponId));

                // When
                IssuedCouponResponse response = couponService.issueCoupon(couponId, userId);

                // Then
                assertAll("쿠폰 발급 결과 검증",
                                () -> assertThat(response.couponId()).isEqualTo(couponId),
                                () -> assertThat(response.userId()).isEqualTo(userId),
                                () -> assertThat(response.couponName()).isEqualTo("신규 가입 쿠폰"),
                                () -> assertThat(response.status()).isEqualTo("AVAILABLE"));

                // 수량은 엔티티를 고쳐 저장하지 않고 원자적 UPDATE로 늘린다 (비동기 발급과 같은 기준)
                verify(couponRepository).increaseIssuedQuantity(couponId);
                verify(couponRepository, never()).save(any(Coupon.class));
                verify(userCouponRepository).save(any(UserCoupon.class));
        }

        @Test
        @DisplayName("쿠폰 발급 실패 - 원자적 증가가 거부되면(소진) 사용자 쿠폰을 저장하지 않는다")
        void 쿠폰발급_실패_원자적소진() {
                // Given: 미리 읽은 쿠폰은 여유가 있어 보이지만, 그 사이 다른 경로가 마지막 수량을 가져감
                Long couponId = 1L;
                Long userId = 1L;
                Coupon coupon = createTestCoupon(couponId, "선착순 쿠폰", Coupon.DiscountType.FIXED, "5000", 10, 9);
                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));
                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId)).thenReturn(Optional.empty());
                when(couponRepository.increaseIssuedQuantity(couponId)).thenReturn(false);

                // When & Then
                assertThatThrownBy(() -> couponService.issueCoupon(couponId, userId))
                                .isInstanceOf(kr.hhplus.be.server.coupon.exception.CouponExhaustedException.class);

                verify(userCouponRepository, never()).save(any(UserCoupon.class));
        }

        @Test
        @DisplayName("쿠폰 발급 실패 - 존재하지 않는 쿠폰으로 발급할 때 예외가 발생한다")
        void 쿠폰발급_실패_쿠폰없음() {
                // Given
                Long couponId = 999L;
                Long userId = 1L;

                when(couponRepository.findById(couponId)).thenReturn(Optional.empty());

                // When & Then
                assertThatThrownBy(() -> couponService.issueCoupon(couponId, userId))
                                .isInstanceOf(CouponNotFoundException.class);

                verify(couponRepository).findById(couponId);
        }

        @Test
        @DisplayName("쿠폰 발급 실패 - 이미 발급받은 쿠폰으로 발급할 때 예외가 발생한다")
        void 쿠폰발급_실패_중복발급() {
                // Given
                Long couponId = 1L;
                Long userId = 1L;
                Coupon coupon = createTestCoupon(couponId, "신규 가입 쿠폰", Coupon.DiscountType.FIXED, "5000", 100, 10);
                UserCoupon existingUserCoupon = createTestUserCoupon(1L, userId, couponId);

                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));
                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.of(existingUserCoupon));

                // When & Then
                assertThatThrownBy(() -> couponService.issueCoupon(couponId, userId))
                                .isInstanceOf(CouponAlreadyIssuedException.class);

                // 중복 발급 차단 시 저장은 일어나지 않아야 함
                verify(couponRepository, never()).save(any(Coupon.class));
                verify(userCouponRepository, never()).save(any(UserCoupon.class));
        }

        @Test
        @DisplayName("쿠폰 발급 실패 - 소진된 쿠폰으로 발급할 때 예외가 발생한다")
        void 쿠폰발급_실패_쿠폰소진() {
                // Given
                Long couponId = 1L;
                Long userId = 1L;
                Coupon exhaustedCoupon = createTestCoupon(couponId, "소진된 쿠폰", Coupon.DiscountType.FIXED, "5000", 10,
                                10); // 이미
                                     // 모두
                                     // 발급됨

                when(couponRepository.findById(couponId)).thenReturn(Optional.of(exhaustedCoupon));

                // When & Then
                assertThatThrownBy(() -> couponService.issueCoupon(couponId, userId))
                                .isInstanceOf(kr.hhplus.be.server.coupon.exception.CouponExhaustedException.class);

                verify(couponRepository, never()).save(any(Coupon.class));
        }

        @Test
        @DisplayName("쿠폰 발급 실패 - 만료된 쿠폰으로 발급할 때 예외가 발생한다")
        void 쿠폰발급_실패_쿠폰만료() {
                // Given
                Long couponId = 1L;
                Long userId = 1L;
                Coupon expiredCoupon = createExpiredCoupon(couponId, "만료된 쿠폰");

                when(couponRepository.findById(couponId)).thenReturn(Optional.of(expiredCoupon));

                // When & Then
                assertThatThrownBy(() -> couponService.issueCoupon(couponId, userId))
                                .isInstanceOf(kr.hhplus.be.server.coupon.exception.CouponExpiredException.class);

                verify(couponRepository, never()).save(any(Coupon.class));
        }

        @Test
        @DisplayName("사용자 쿠폰 목록 조회 성공")
        void 사용자쿠폰목록조회_성공() {
                // Given
                Long userId = 1L;
                List<UserCoupon> userCoupons = List.of(
                                createTestUserCoupon(1L, userId, 1L),
                                createTestUserCoupon(2L, userId, 2L));

                Coupon coupon1 = createTestCoupon(1L, "쿠폰1", Coupon.DiscountType.FIXED, "5000", 100, 10);
                Coupon coupon2 = createTestCoupon(2L, "쿠폰2", Coupon.DiscountType.PERCENTAGE, "10", 50, 5);

                when(userCouponRepository.findByUserId(userId)).thenReturn(userCoupons);

                // ✅ N+1 해결: ArgumentMatchers 사용하여 유연한 매칭
                when(couponRepository.findAllById(anySet()))
                                .thenReturn(List.of(coupon1, coupon2));

                // When
                List<UserCouponResponse> responses = couponService.getUserCoupons(userId);

                // Then
                assertThat(responses).hasSize(2);
                assertThat(responses)
                                .extracting(UserCouponResponse::couponName)
                                .containsExactly("쿠폰1", "쿠폰2");

                verify(userCouponRepository).findByUserId(userId);
                verify(couponRepository).findAllById(anySet()); // ✅ N+1 해결 검증
        }

        @Test
        @DisplayName("쿠폰 검증 성공 - 사용 가능한 쿠폰으로 검증할 때 할인 금액을 계산한다")
        void 쿠폰검증_성공_정률할인() {
                // Given
                Long userId = 1L;
                Long couponId = 1L;
                BigDecimal orderAmount = new BigDecimal("150000");

                // 10% 할인, 최대 50,000원, 최소 주문 100,000원
                Coupon coupon = createTestCoupon(couponId, "10% 할인 쿠폰", Coupon.DiscountType.PERCENTAGE, "10", 50, 10);
                coupon.setMaxDiscountAmountForTest(new BigDecimal("50000"));
                coupon.setMinimumOrderAmountForTest(new BigDecimal("100000"));

                UserCoupon userCoupon = createTestUserCoupon(1L, userId, couponId);

                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.of(userCoupon));
                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));

                // When
                CouponValidationResponse response = couponService.validateAndCalculateDiscount(userId, couponId,
                                orderAmount);

                // Then
                assertThat(response.usable()).isTrue();
                assertThat(response.discountAmount()).isEqualByComparingTo(new BigDecimal("15000")); // 150,000 * 10% =
                                                                                                     // 15,000
                assertThat(response.finalAmount()).isEqualByComparingTo(new BigDecimal("135000")); // 150,000 - 15,000
                assertThat(response.reason()).isNull();

                verify(userCouponRepository).findByUserIdAndCouponId(userId, couponId);
                verify(couponRepository).findById(couponId);
        }

        @Test
        @DisplayName("쿠폰 검증 실패 - 최소 주문 금액 미달 시 사용 불가")
        void 쿠폰검증_실패_최소주문금액미달() {
                // Given
                Long userId = 1L;
                Long couponId = 1L;
                BigDecimal orderAmount = new BigDecimal("50000"); // 최소 주문 금액(100,000원) 미달

                Coupon coupon = createTestCoupon(couponId, "10% 할인 쿠폰", Coupon.DiscountType.PERCENTAGE, "10", 50, 10);
                coupon.setMinimumOrderAmountForTest(new BigDecimal("100000"));

                UserCoupon userCoupon = createTestUserCoupon(1L, userId, couponId);

                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.of(userCoupon));
                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));

                // When
                CouponValidationResponse response = couponService.validateAndCalculateDiscount(userId, couponId,
                                orderAmount);

                // Then
                assertThat(response.usable()).isFalse();
                assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.ZERO);
                assertThat(response.finalAmount()).isEqualByComparingTo(orderAmount);
                assertThat(response.reason()).contains("최소 주문 금액");
        }

        @Test
        @DisplayName("쿠폰 검증 실패 - 보유하지 않은 쿠폰으로 검증할 때 사용 불가")
        void 쿠폰검증_실패_보유하지않은쿠폰() {
                // Given
                Long userId = 1L;
                Long couponId = 1L;
                BigDecimal orderAmount = new BigDecimal("150000");

                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.empty());

                // When
                CouponValidationResponse response = couponService.validateAndCalculateDiscount(userId, couponId,
                                orderAmount);

                // Then
                assertThat(response.usable()).isFalse();
                assertThat(response.discountAmount()).isEqualByComparingTo(BigDecimal.ZERO);
                assertThat(response.finalAmount()).isEqualByComparingTo(orderAmount);
                assertThat(response.reason()).contains("보유하지 않은 쿠폰");
        }

        @Test
        @DisplayName("쿠폰 사용 성공 - 원자적으로 사용 처리하고 할인 금액을 반환한다")
        void 쿠폰사용_성공() {
                // Given: 5000원 정액 할인
                Long userId = 1L;
                Long couponId = 1L;
                Coupon coupon = createTestCoupon(couponId, "5000원 할인", Coupon.DiscountType.FIXED, "5000", 100, 10);
                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.of(createTestUserCoupon(1L, userId, couponId)));
                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));
                when(userCouponRepository.markUsed(userId, couponId)).thenReturn(true);

                // When
                BigDecimal discountAmount = couponService.useCoupon(userId, couponId, new BigDecimal("100000"));

                // Then: 상태를 읽어 use() 후 저장하지 않는다 (동시 주문이 모두 "사용 가능"을 볼 수 있음)
                assertThat(discountAmount).isEqualByComparingTo(new BigDecimal("5000"));
                verify(userCouponRepository).markUsed(userId, couponId);
                verify(userCouponRepository, never()).save(any(UserCoupon.class));
        }

        @Test
        @DisplayName("쿠폰 사용 실패 - 다른 주문이 먼저 사용했으면 원자적 사용이 거부되고 예외가 발생한다")
        void 쿠폰사용_실패_이미사용() {
                // Given: 미리 읽은 보유 쿠폰은 사용 가능 상태지만, 그 사이 다른 주문이 사용함
                Long userId = 1L;
                Long couponId = 1L;
                when(userCouponRepository.findByUserIdAndCouponId(userId, couponId))
                                .thenReturn(Optional.of(createTestUserCoupon(1L, userId, couponId)));
                when(couponRepository.findById(couponId)).thenReturn(Optional.of(
                                createTestCoupon(couponId, "5000원 할인", Coupon.DiscountType.FIXED, "5000", 100, 10)));
                when(userCouponRepository.markUsed(userId, couponId)).thenReturn(false);

                // When & Then
                assertThatThrownBy(() -> couponService.useCoupon(userId, couponId, new BigDecimal("100000")))
                                .isInstanceOf(kr.hhplus.be.server.coupon.exception.CouponAlreadyUsedException.class);
        }

        @Test
        @DisplayName("특정 쿠폰 조회 성공")
        void 특정쿠폰조회_성공() {
                // Given
                Long couponId = 1L;
                Coupon coupon = createTestCoupon(couponId, "테스트 쿠폰", Coupon.DiscountType.FIXED, "5000", 100, 10);

                when(couponRepository.findById(couponId)).thenReturn(Optional.of(coupon));

                // When
                AvailableCouponResponse response = couponService.getCoupon(couponId);

                // Then
                assertThat(response).isNotNull();
                assertThat(response.id()).isEqualTo(couponId);
                assertThat(response.name()).isEqualTo("테스트 쿠폰");
                assertThat(response.discountType()).isEqualTo("FIXED");

                verify(couponRepository).findById(couponId);
        }

        @Test
        @DisplayName("특정 쿠폰 조회 실패 - 존재하지 않는 쿠폰 조회 시 예외가 발생한다")
        void 특정쿠폰조회_실패_쿠폰없음() {
                // Given
                Long couponId = 999L;

                when(couponRepository.findById(couponId)).thenReturn(Optional.empty());

                // When & Then
                assertThatThrownBy(() -> couponService.getCoupon(couponId))
                                .isInstanceOf(CouponNotFoundException.class);

                verify(couponRepository).findById(couponId);
        }

        /**
         * 테스트용 Coupon 객체 생성 헬퍼 메서드
         */
        @Test
        @DisplayName("비동기 발급 확정: 처음 온 메시지는 수량을 올리고 발급한다")
        void 비동기발급확정_발급() {
                when(userCouponRepository.findByUserIdAndCouponId(1L, 10L)).thenReturn(Optional.empty());
                when(couponRepository.increaseIssuedQuantity(10L)).thenReturn(true);
                when(userCouponRepository.save(any(UserCoupon.class))).thenReturn(createTestUserCoupon(100L, 1L, 10L));

                AsyncIssueResult result = couponService.confirmAsyncIssue(10L, 1L);

                assertThat(result.outcome()).isEqualTo(AsyncIssueResult.Outcome.ISSUED);
                assertThat(result.userCouponId()).isEqualTo(100L);
        }

        @Test
        @DisplayName("비동기 발급 확정: 재전달된 메시지는 수량을 건드리지 않고 이미 발급됨을 돌려준다")
        void 비동기발급확정_이미발급() {
                when(userCouponRepository.findByUserIdAndCouponId(1L, 10L))
                                .thenReturn(Optional.of(createTestUserCoupon(100L, 1L, 10L)));

                AsyncIssueResult result = couponService.confirmAsyncIssue(10L, 1L);

                assertThat(result.outcome()).isEqualTo(AsyncIssueResult.Outcome.ALREADY_ISSUED);
                assertThat(result.userCouponId()).isEqualTo(100L);
                verify(couponRepository, never()).increaseIssuedQuantity(anyLong());
                verify(userCouponRepository, never()).save(any(UserCoupon.class));
        }

        @Test
        @DisplayName("비동기 발급 확정: DB 기준 소진이면 예외 없이 소진을 돌려주고 저장하지 않는다")
        void 비동기발급확정_소진() {
                when(userCouponRepository.findByUserIdAndCouponId(1L, 10L)).thenReturn(Optional.empty());
                when(couponRepository.increaseIssuedQuantity(10L)).thenReturn(false);

                AsyncIssueResult result = couponService.confirmAsyncIssue(10L, 1L);

                assertThat(result.outcome()).isEqualTo(AsyncIssueResult.Outcome.EXHAUSTED);
                verify(userCouponRepository, never()).save(any(UserCoupon.class));
        }

        private Coupon createTestCoupon(Long id, String name, Coupon.DiscountType discountType,
                        String discountValue, Integer totalQuantity, Integer issuedQuantity) {
                Coupon coupon = new Coupon(
                                name,
                                discountType,
                                new BigDecimal(discountValue),
                                totalQuantity,
                                new BigDecimal("100000"), // maxDiscountAmount
                                new BigDecimal("0"), // minimumOrderAmount
                                LocalDateTime.now().plusDays(30) // expiredAt
                );
                coupon.setIdForTest(id);
                coupon.setIssuedQuantityForTest(issuedQuantity);
                coupon.setCreatedAtForTest(LocalDateTime.now());
                coupon.setUpdatedAtForTest(LocalDateTime.now());
                return coupon;
        }

        /**
         * 테스트용 만료된 Coupon 객체 생성 헬퍼 메서드
         */
        private Coupon createExpiredCoupon(Long id, String name) {
                Coupon coupon = new Coupon(
                                name,
                                Coupon.DiscountType.FIXED,
                                new BigDecimal("5000"),
                                100,
                                new BigDecimal("5000"),
                                new BigDecimal("0"),
                                LocalDateTime.now().minusDays(1) // 이미 만료됨
                );
                coupon.setIdForTest(id);
                coupon.setIssuedQuantityForTest(10);
                return coupon;
        }

        /**
         * 테스트용 UserCoupon 객체 생성 헬퍼 메서드
         */
        private UserCoupon createTestUserCoupon(Long id, Long userId, Long couponId) {
                UserCoupon userCoupon = new UserCoupon(userId, couponId);
                userCoupon.setIdForTest(id);
                userCoupon.setCreatedAtForTest(LocalDateTime.now());
                userCoupon.setUpdatedAtForTest(LocalDateTime.now());
                return userCoupon;
        }
}