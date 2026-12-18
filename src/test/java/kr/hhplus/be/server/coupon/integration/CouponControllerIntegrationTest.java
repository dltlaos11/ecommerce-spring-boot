package kr.hhplus.be.server.coupon.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import kr.hhplus.be.server.support.TestDataHelper;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.order.dto.OrderResponse;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.common.test.IntegrationTestBase;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.dto.AvailableCouponResponse;
import kr.hhplus.be.server.coupon.dto.CouponValidationRequest;
import kr.hhplus.be.server.coupon.dto.CouponValidationResponse;
import kr.hhplus.be.server.coupon.dto.IssueCouponRequest;
import kr.hhplus.be.server.coupon.dto.IssuedCouponResponse;
import kr.hhplus.be.server.coupon.dto.UserCouponResponse;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;

/**
 * 쿠폰 API 통합 테스트
 *
 * 클래스에 @Transactional을 두지 않는다. 두면 테스트가 저장한 쿠폰이 커밋되지 않아, 별도 트랜잭션으로 도는 서버(HTTP)가 보지 못한다.
 * 과거 "쿠폰 사용 가능 여부 확인" 테스트는 이 때문에 발급이 404로 실패하고 검증 결과가 usable=false(보유하지 않은 쿠폰)였는데,
 * success=true만 확인해서 통과했다(실측).
 *
 * 테스트마다 자기 쿠폰을 만들어 쓴다. DataLoader 쿠폰의 남은 수량·조건에 기대지 않는다.
 */
@DisplayName("쿠폰 API 통합 테스트")
class CouponControllerIntegrationTest extends IntegrationTestBase {

    private static final ParameterizedTypeReference<CommonResponse<List<AvailableCouponResponse>>> AVAILABLE_LIST =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<AvailableCouponResponse>> AVAILABLE =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<IssuedCouponResponse>> ISSUED =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<List<UserCouponResponse>>> USER_COUPONS =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<CouponValidationResponse>> VALIDATION =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<OrderResponse>> ORDER =
            new ParameterizedTypeReference<>() {};

    @Autowired
    private CouponRepository couponRepository;

    @Autowired
    private UserCouponRepository userCouponRepository;

    @Autowired
    private TestDataHelper testDataHelper;

    @Test
    @DisplayName("사용자가 현재 발급 가능한 쿠폰 목록을 조회할 수 있다")
    void 사용자가_현재_발급_가능한_쿠폰_목록을_조회할_수_있다() {
        Coupon available = saveFixedCoupon("발급가능쿠폰", 100, LocalDateTime.now().plusDays(30));
        Coupon expired = saveFixedCoupon("만료쿠폰", 100, LocalDateTime.now().minusDays(1));

        ResponseEntity<CommonResponse<List<AvailableCouponResponse>>> response =
                exchange(HttpMethod.GET, "/api/v1/coupons/available", null, AVAILABLE_LIST);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getData()).extracting(AvailableCouponResponse::id)
                .contains(available.getId())
                .doesNotContain(expired.getId());
    }

    @Test
    @DisplayName("사용자가 특정 쿠폰의 상세 정보를 조회할 수 있다")
    void 사용자가_특정_쿠폰의_상세_정보를_조회할_수_있다() {
        Coupon coupon = saveFixedCoupon("상세조회쿠폰", 100, LocalDateTime.now().plusDays(30));

        ResponseEntity<CommonResponse<AvailableCouponResponse>> response =
                exchange(HttpMethod.GET, "/api/v1/coupons/" + coupon.getId(), null, AVAILABLE);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        AvailableCouponResponse body = response.getBody().getData();
        assertThat(body.id()).isEqualTo(coupon.getId());
        assertThat(body.name()).isEqualTo(coupon.getName());
        assertThat(body.discountType()).isEqualTo("FIXED");
        assertThat(body.discountValue()).isEqualByComparingTo("5000");
        assertThat(body.totalQuantity()).isEqualTo(100);
        assertThat(body.remainingQuantity()).isEqualTo(100);
    }

    @Test
    @DisplayName("존재하지 않는 쿠폰을 조회하려고 하면 실패한다")
    void 존재하지_않는_쿠폰을_조회하려고_하면_실패한다() {
        ResponseEntity<CommonResponse<AvailableCouponResponse>> response =
                exchange(HttpMethod.GET, "/api/v1/coupons/99999999", null, AVAILABLE);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().getError().getCode()).isEqualTo("COUPON_NOT_FOUND");
    }

    @Test
    @DisplayName("사용자가 사용 가능한 쿠폰을 발급받을 수 있다")
    void 사용자가_사용_가능한_쿠폰을_발급받을_수_있다() {
        Coupon coupon = saveFixedCoupon("발급쿠폰", 100, LocalDateTime.now().plusDays(30));
        Long userId = generateUniqueUserId();

        ResponseEntity<CommonResponse<IssuedCouponResponse>> response = issue(coupon.getId(), userId);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        IssuedCouponResponse issued = response.getBody().getData();
        assertThat(issued.couponId()).isEqualTo(coupon.getId());
        assertThat(issued.userId()).isEqualTo(userId);
        assertThat(issued.status()).isEqualTo("AVAILABLE");

        // 서버 트랜잭션이 커밋한 결과: 발급 수량 +1, 사용자 쿠폰 1장
        assertThat(couponRepository.findById(coupon.getId()).orElseThrow().getIssuedQuantity()).isEqualTo(1);
        assertThat(issuedCount(userId, coupon.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("이미 발급받은 쿠폰을 다시 발급받으려고 하면 실패한다")
    void 이미_발급받은_쿠폰을_다시_발급받으려고_하면_실패한다() {
        Coupon coupon = saveFixedCoupon("중복발급쿠폰", 100, LocalDateTime.now().plusDays(30));
        Long userId = generateUniqueUserId();
        assertThat(issue(coupon.getId(), userId).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<CommonResponse<IssuedCouponResponse>> response = issue(coupon.getId(), userId);

        // 과거에는 "트랜잭션 격리 때문에 중복 검증이 안 될 수 있다"며 201도 허용해, 중복 방지가 깨져도 통과했다.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(response.getBody().getError().getCode()).isEqualTo("COUPON_ALREADY_ISSUED");
        assertThat(couponRepository.findById(coupon.getId()).orElseThrow().getIssuedQuantity()).isEqualTo(1);
        assertThat(issuedCount(userId, coupon.getId())).isEqualTo(1);
    }

    @Test
    @DisplayName("사용자가 자신이 보유한 쿠폰 목록을 조회할 수 있다")
    void 사용자가_자신이_보유한_쿠폰_목록을_조회할_수_있다() {
        Coupon coupon = saveFixedCoupon("보유목록쿠폰", 100, LocalDateTime.now().plusDays(30));
        Long userId = generateUniqueUserId();
        assertThat(issue(coupon.getId(), userId).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<CommonResponse<List<UserCouponResponse>>> response =
                exchange(HttpMethod.GET, "/api/v1/coupons/users/" + userId, null, USER_COUPONS);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().getData())
                .singleElement()
                .satisfies(userCoupon -> {
                    assertThat(userCoupon.couponId()).isEqualTo(coupon.getId());
                    assertThat(userCoupon.status()).isEqualTo("AVAILABLE");
                });
    }

    @Test
    @DisplayName("사용자가 주문 시 쿠폰 사용 가능 여부와 할인 금액을 확인할 수 있다")
    void 사용자가_주문_시_쿠폰_사용_가능_여부를_확인할_수_있다() {
        // 10% 할인, 최대 50,000원, 최소 주문 100,000원
        Coupon coupon = couponRepository.save(new Coupon(generateUniqueProductName("검증쿠폰"),
                Coupon.DiscountType.PERCENTAGE, new BigDecimal("10"), 100,
                new BigDecimal("50000"), new BigDecimal("100000"), LocalDateTime.now().plusDays(30)));
        Long userId = generateUniqueUserId();
        assertThat(issue(coupon.getId(), userId).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<CommonResponse<CouponValidationResponse>> response = exchange(HttpMethod.POST,
                "/api/v1/coupons/validate",
                new CouponValidationRequest(userId, coupon.getId(), new BigDecimal("150000")), VALIDATION);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        CouponValidationResponse validation = response.getBody().getData();
        assertThat(validation.usable()).isTrue();
        assertThat(validation.discountAmount()).isEqualByComparingTo("15000");
        assertThat(validation.finalAmount()).isEqualByComparingTo("135000");
    }

    @Test
    @DisplayName("잘못된 요청으로 쿠폰 발급을 시도하면 실패한다")
    void 잘못된_요청으로_쿠폰_발급을_시도하면_실패한다() {
        Coupon coupon = saveFixedCoupon("잘못된요청쿠폰", 100, LocalDateTime.now().plusDays(30));

        ResponseEntity<CommonResponse<IssuedCouponResponse>> response = issue(coupon.getId(), null); // userId 누락

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getError().getCode()).isEqualTo("VALIDATION_ERROR");
        assertThat(couponRepository.findById(coupon.getId()).orElseThrow().getIssuedQuantity()).isZero();
    }

    @Test
    @DisplayName("비동기(선착순) 전용 쿠폰을 동기 API로 발급하면 400으로 거절하고 발급 수는 그대로다")
    void 비동기_전용_쿠폰은_동기_API로_발급할_수_없다() {
        Coupon asyncCoupon = couponRepository.save(new Coupon(generateUniqueProductName("비동기쿠폰"),
                Coupon.DiscountType.FIXED, new BigDecimal("5000"), 100, new BigDecimal("5000"), BigDecimal.ZERO,
                LocalDateTime.now().plusDays(30), Coupon.IssueType.ASYNC));

        ResponseEntity<CommonResponse<IssuedCouponResponse>> response = issue(asyncCoupon.getId(), generateUniqueUserId());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().getError().getCode()).isEqualTo("COUPON_ISSUE_TYPE_MISMATCH");
        assertThat(couponRepository.findById(asyncCoupon.getId()).orElseThrow().getIssuedQuantity()).isZero();
    }

    @Test
    @DisplayName("이미 사용한 쿠폰으로 다시 주문하면 409 COUPON_ALREADY_USED (과거에는 400 INVALID_PARAMETER)")
    void 사용한_쿠폰으로_주문하면_409() {
        Coupon coupon = saveFixedCoupon("재사용쿠폰", 100, LocalDateTime.now().plusDays(30));
        Long userId = generateUniqueUserId();
        testDataHelper.createUserBalanceWithAmount(userId, new BigDecimal("100000"));
        Product product = testDataHelper.createTestProduct(generateUniqueProductName("쿠폰주문상품"), new BigDecimal("20000"), 10);
        assertThat(issue(coupon.getId(), userId).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        CreateOrderRequest order = new CreateOrderRequest(userId, List.of(new OrderItemRequest(product.getId(), 1)), coupon.getId());
        assertThat(exchange(HttpMethod.POST, "/api/v1/orders", order, ORDER).getStatusCode()).isEqualTo(HttpStatus.CREATED);

        ResponseEntity<CommonResponse<OrderResponse>> second = exchange(HttpMethod.POST, "/api/v1/orders", order, ORDER);

        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(second.getBody().getError().getCode()).isEqualTo("COUPON_ALREADY_USED");
    }

    private Coupon saveFixedCoupon(String name, int totalQuantity, LocalDateTime expiredAt) {
        return couponRepository.save(new Coupon(generateUniqueProductName(name), Coupon.DiscountType.FIXED,
                new BigDecimal("5000"), totalQuantity, new BigDecimal("5000"), BigDecimal.ZERO, expiredAt));
    }

    private ResponseEntity<CommonResponse<IssuedCouponResponse>> issue(Long couponId, Long userId) {
        return exchange(HttpMethod.POST, "/api/v1/coupons/" + couponId + "/issue", new IssueCouponRequest(userId),
                ISSUED);
    }

    private long issuedCount(Long userId, Long couponId) {
        return userCouponRepository.findByUserId(userId).stream()
                .filter(userCoupon -> userCoupon.getCouponId().equals(couponId))
                .count();
    }

    private <T> ResponseEntity<CommonResponse<T>> exchange(HttpMethod method, String url, Object body,
            ParameterizedTypeReference<CommonResponse<T>> type) {
        return restTemplate.exchange(url, method, body == null ? null : new HttpEntity<>(body), type);
    }
}
