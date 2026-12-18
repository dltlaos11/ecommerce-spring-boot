package kr.hhplus.be.server.coupon.integration;


import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.common.exception.BusinessException;
import kr.hhplus.be.server.common.test.UniqueIds;
import kr.hhplus.be.server.common.test.IntegrationTest;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueRequest;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 비동기 쿠폰 시스템 통합 테스트
 * 
 * Redis TestContainer와 함께 실제 Redis 동작을 검증
 */
@IntegrationTest
@Transactional
class AsyncCouponIntegrationTest {

    @Autowired
    private RedisCouponService redisCouponService;

    @Autowired
    private kr.hhplus.be.server.coupon.consumer.CouponIssueConsumer couponIssueConsumer;

    @Autowired
    private CouponRepository couponRepository;

    @Autowired
    private UserCouponRepository userCouponRepository;

    @Autowired
    private StringRedisTemplate redisTemplate;

    private Coupon testCoupon;

    @BeforeEach
    void setUp() {
        // Redis 데이터 초기화
        redisTemplate.getConnectionFactory().getConnection().flushAll();

        // 테스트용 쿠폰 생성
        testCoupon = new Coupon(
            "선착순 테스트 쿠폰",
            Coupon.DiscountType.PERCENTAGE,
            new BigDecimal("10"),
            10, // 총 10개 한정
            new BigDecimal("1000"),
            new BigDecimal("10000"),
            LocalDateTime.now().plusDays(30),
            Coupon.IssueType.ASYNC // 비동기 경로는 비동기 전용 쿠폰만 받는다
        );
        testCoupon = couponRepository.save(testCoupon);

        // Redis 재고 초기화
        redisCouponService.initializeCouponStock(testCoupon.getId());
    }

    @Test
    @DisplayName("비동기 쿠폰 발급 요청 시 Redis에서 재고를 선점하고 PENDING 상태를 반환한다")
    void requestCouponIssueAsync_ShouldReserveStockAndReturnPending() {
        // Given
        Long userId = UniqueIds.nextUserId();
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, testCoupon.getId());

        // When
        AsyncCouponIssueResponse response = redisCouponService.requestCouponIssueAsync(request);

        // Then
        assertThat(response).isNotNull();
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.requestId()).isNotNull();
        assertThat(response.requestedAt()).isNotNull();

        // Redis 재고가 원자적으로 선점(차감)되었는지 확인
        Integer currentStock = redisCouponService.getCurrentStock(testCoupon.getId());
        assertThat(currentStock).isEqualTo(9); // 10 -> 9

        // 실제 DB 발급은 이벤트 소비자(Kafka 컨슈머)가 비동기로 수행하므로
        // 이 시점에는 아직 UserCoupon이 없어야 한다
        assertThat(userCouponRepository.findByUserIdAndCouponId(userId, testCoupon.getId()))
                .isEmpty();
    }

    @Test
    @DisplayName("동시에 여러 사용자가 쿠폰 발급을 요청해도 정확한 수량만 발급된다")
    void concurrentCouponIssueRequests_ShouldHandleCorrectly() throws InterruptedException {
        // Given
        int threadCount = 15; // 쿠폰 10개보다 많은 요청
        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch latch = new CountDownLatch(threadCount);

        // When: 동시에 여러 사용자가 요청
        java.util.concurrent.atomic.AtomicInteger accepted = new java.util.concurrent.atomic.AtomicInteger();
        for (int i = 1; i <= threadCount; i++) {
            final long userId = i;
            executorService.submit(() -> {
                try {
                    AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, testCoupon.getId());
                    redisCouponService.requestCouponIssueAsync(request);
                    accepted.incrementAndGet();
                } catch (Exception e) {
                    // 재고 소진 등의 예외는 예상된 동작
                    System.out.println("사용자 " + userId + " 요청 실패: " + e.getMessage());
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await(10, TimeUnit.SECONDS);
        executorService.shutdown();

        // Then: 선착순 판정은 Redis에서 끝난다. 정확히 재고(10)만큼만 접수되고 재고는 0에서 멈춘다.
        // (과거 이 테스트는 쓰이지 않는 Redis 대기열 + 워커로 DB 저장까지 돌렸다. 운영 경로의 DB 저장은 Kafka 컨슈머)
        Integer finalStock = redisCouponService.getCurrentStock(testCoupon.getId());
        assertThat(accepted.get()).isEqualTo(10);
        assertThat(finalStock).isZero();
    }

    @Test
    @DisplayName("중복 발급 방지가 정상 동작한다")
    void duplicateIssueRequest_ShouldBeRejected() {
        // Given
        Long userId = UniqueIds.nextUserId();
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, testCoupon.getId());

        // When: 첫 번째 요청 성공
        AsyncCouponIssueResponse firstResponse = redisCouponService.requestCouponIssueAsync(request);
        assertThat(firstResponse.status()).isEqualTo("PENDING");

        // Then: 두 번째 요청은 중복 발급 예외 발생
        org.junit.jupiter.api.Assertions.assertThrows(
            kr.hhplus.be.server.coupon.exception.CouponAlreadyIssuedException.class,
            () -> redisCouponService.requestCouponIssueAsync(request)
        );
    }

    @Test
    @DisplayName("재고 소진 시 요청이 거부된다")
    void stockExhausted_ShouldRejectRequest() {
        // Given: 재고를 0으로 설정
        String stockKey = "coupon:stock:" + testCoupon.getId();
        redisTemplate.opsForValue().set(stockKey, "0");

        Long userId = UniqueIds.nextUserId();
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, testCoupon.getId());

        // When & Then
        org.junit.jupiter.api.Assertions.assertThrows(
            kr.hhplus.be.server.coupon.exception.CouponExhaustedException.class,
            () -> redisCouponService.requestCouponIssueAsync(request)
        );
    }

    @Test
    @DisplayName("요청 상태 조회가 정상 동작한다")
    void getRequestStatus_ShouldReturnCorrectStatus() {
        // Given
        Long userId = UniqueIds.nextUserId();
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, testCoupon.getId());

        // When
        AsyncCouponIssueResponse response = redisCouponService.requestCouponIssueAsync(request);
        String requestId = response.requestId();

        // Then: 처리 전 상태 확인
        AsyncCouponIssueResponse status = redisCouponService.getRequestStatus(requestId);
        assertThat(status.status()).isEqualTo("PENDING");
        assertThat(status.requestId()).isEqualTo(requestId);

        // 운영 경로처럼 컨슈머가 이벤트를 처리하면 COMPLETED로 바뀐다
        // (테스트 프로파일에는 브로커가 없어 컨슈머를 직접 호출)
        couponIssueConsumer.handleCouponIssue(
                kr.hhplus.be.server.coupon.event.CouponIssueEvent.create(testCoupon.getId(), userId, requestId),
                "user:" + userId, 0, 0L, null);

        AsyncCouponIssueResponse finalStatus = redisCouponService.getRequestStatus(requestId);
        assertThat(finalStatus.status()).isEqualTo("COMPLETED");
        assertThat(finalStatus.completedAt()).isNotNull();
    }

    @Test
    @DisplayName("동기 발급 쿠폰을 비동기로 요청하면 거절하고, Redis에 재고를 만들지 않는다")
    void 동기_쿠폰을_비동기로_요청하면_거절한다() {
        // 과거: 요청 시 재고 키가 없으면 DB에서 자동 적재해, 동기 쿠폰도 비동기로 발급됐다.
        // 동기로 이미 받은 사용자라면 Redis 게이트를 통과해 재고만 줄고 돌아오지 않았다 (실제 남은 199, Redis 198).
        Coupon syncCoupon = couponRepository.save(new Coupon("동기 쿠폰", Coupon.DiscountType.FIXED,
                new BigDecimal("1000"), 10, null, BigDecimal.ZERO, LocalDateTime.now().plusDays(30)));
        Long userId = UniqueIds.nextUserId();

        assertThatThrownBy(() -> redisCouponService.requestCouponIssueAsync(
                new AsyncCouponIssueRequest(userId, syncCoupon.getId())))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getErrorCode())
                .isEqualTo(ErrorCode.COUPON_ISSUE_TYPE_MISMATCH);

        assertThat(redisTemplate.hasKey("coupon:stock:" + syncCoupon.getId())).isFalse();
        assertThat(redisTemplate.opsForSet().isMember("coupon:issued:" + syncCoupon.getId(), userId.toString())).isFalse();
    }
}
