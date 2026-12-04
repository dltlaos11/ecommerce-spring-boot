package kr.hhplus.be.server.coupon.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.coupon.consumer.CouponIssueDltConsumer;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueRequest;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.event.CouponIssueEvent;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import kr.hhplus.be.server.support.TestDataHelper;

/**
 * 쿠폰 DLT 보상 통합 테스트 (실제 Redis·MySQL)
 *
 * 테스트 프로파일에는 Kafka 브로커가 없어, 요청 단계에서 발행된 이벤트를 컨슈머가 처리하지 않는다.
 * 즉 "Redis에서는 당첨, DB에는 미저장"인 상태가 그대로 만들어지고, 거기에 DLT 컨슈머를 직접 호출한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CouponIssueDltIntegrationTest {

    @Autowired
    private RedisCouponService redisCouponService;
    @Autowired
    private CouponIssueDltConsumer dltConsumer;
    @Autowired
    private UserCouponRepository userCouponRepository;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private TestDataHelper testDataHelper;

    @Test
    @DisplayName("DB 저장에 끝내 실패한 발급은 Redis 재고·발급 기록을 되돌리고, 다시 와도 재고를 두 번 늘리지 않는다")
    void DB_미저장_발급은_보상하고_재전달돼도_한_번만_되돌린다() {
        // Given: Redis에서 당첨 (재고 10 → 9, 발급 기록 추가)
        Coupon coupon = testDataHelper.createLimitedCoupon(10);
        redisCouponService.initializeCouponStock(coupon.getId());
        long userId = 9601L;
        AsyncCouponIssueResponse response = redisCouponService.requestCouponIssueAsync(
                new AsyncCouponIssueRequest(userId, coupon.getId()));
        assertThat(redisCouponService.getCurrentStock(coupon.getId())).isEqualTo(9);

        CouponIssueEvent event = CouponIssueEvent.create(coupon.getId(), userId, response.requestId());

        // When: DLT로 온 메시지를 두 번 처리 (DLT도 at-least-once)
        dltConsumer.handle(event, 0, 0L);
        dltConsumer.handle(event, 0, 1L);

        // Then: 재고는 정확히 1만 복구, 발급 기록 삭제, 요청 상태 FAILED
        assertThat(redisCouponService.getCurrentStock(coupon.getId())).isEqualTo(10);
        assertThat(redisTemplate.opsForSet().isMember("coupon:issued:" + coupon.getId(), String.valueOf(userId)))
                .isFalse();
        assertThat(redisCouponService.getRequestStatus(response.requestId()).status()).isEqualTo("FAILED");

        // 그리고 사용자는 다시 요청할 수 있다
        AsyncCouponIssueResponse retry = redisCouponService.requestCouponIssueAsync(
                new AsyncCouponIssueRequest(userId, coupon.getId()));
        assertThat(retry.status()).isEqualTo("PENDING");
    }

    @Test
    @DisplayName("DB에 이미 발급돼 있으면 보상하지 않고 요청 상태를 COMPLETED로 맞춘다")
    void DB에_발급돼_있으면_보상하지_않는다() {
        // Given: Redis 당첨 + DB에도 저장됨 (마지막 실패가 DB 커밋 이후에 난 경우)
        Coupon coupon = testDataHelper.createLimitedCoupon(10);
        redisCouponService.initializeCouponStock(coupon.getId());
        long userId = 9602L;
        AsyncCouponIssueResponse response = redisCouponService.requestCouponIssueAsync(
                new AsyncCouponIssueRequest(userId, coupon.getId()));
        UserCoupon saved = userCouponRepository.save(new UserCoupon(userId, coupon.getId()));

        // When
        dltConsumer.handle(CouponIssueEvent.create(coupon.getId(), userId, response.requestId()), 0, 0L);

        // Then: 재고·발급 기록 그대로, 상태 COMPLETED
        assertThat(redisCouponService.getCurrentStock(coupon.getId())).isEqualTo(9);
        assertThat(redisTemplate.opsForSet().isMember("coupon:issued:" + coupon.getId(), String.valueOf(userId)))
                .isTrue();
        AsyncCouponIssueResponse status = redisCouponService.getRequestStatus(response.requestId());
        assertThat(status.status()).isEqualTo("COMPLETED");
        assertThat(status.issuedCouponId()).isEqualTo(saved.getId());
    }
}
