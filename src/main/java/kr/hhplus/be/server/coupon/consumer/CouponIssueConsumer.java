package kr.hhplus.be.server.coupon.consumer;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.event.CouponIssueEvent;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 쿠폰 발급 Kafka Consumer
 * 
 * - 멱등성 보장: 중복 발급 체크 (쿠폰ID + 유저ID)
 * - DB 영속화: 안정적인 쿠폰 발급 완료 처리
 * - 에러 처리: 실패 시 재시도 및 DLQ 처리
 * 
 * -> Consumer에서 비즈니스 멱등성을 직접 구현해야 함
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponIssueConsumer {

    private final UserCouponRepository userCouponRepository;
    private final CouponRepository couponRepository;

    /**
     * 요청 상태(coupon:request:*) 전이용.
     * DB 영속화 후 COMPLETED로 바꿔주지 않으면 폴링 API가 영원히 PENDING을 반환한다.
     */
    private final RedisCouponService redisCouponService;

    /**
     * 쿠폰 발급 이벤트 처리
     * 
     * 파티션 전략:
     * - 쿠폰ID를 키로 사용하여 동일 쿠폰은 같은 파티션으로
     * - 단일 쿠폰의 순서 보장 (선착순 보장)
     */
    @KafkaListener(topics = "${kafka.topics.coupon-issue}", groupId = "${kafka.consumer-groups.coupon-issue}", concurrency = "${app.kafka.listeners.coupon-issue.concurrency:3}")
    @Transactional
    public void handleCouponIssue(
            @Payload CouponIssueEvent event,
            @Header(name = KafkaHeaders.RECEIVED_KEY) String key,
            @Header(name = KafkaHeaders.RECEIVED_PARTITION) int partition,
            @Header(name = KafkaHeaders.OFFSET) long offset,
            @Header(name = "eventId", required = false) String eventId) {

        log.info("📥 쿠폰 발급 이벤트 수신: " +
                "eventId={}, couponId={}, userId={}, partition={}, offset={}",
                event.eventId(), event.couponId(), event.userId(), partition, offset);

        try {
            // 1단계: 멱등성 보장 - 중복 발급 체크
            if (isAlreadyIssued(event.couponId(), event.userId())) {
                log.info("⚠️ 이미 발급된 쿠폰 스킵: couponId={}, userId={}, eventId={}",
                        event.couponId(), event.userId(), event.eventId());

                // 재처리(재시도/오프셋 리셋)로 들어온 중복도 요청 상태는 완료로 맞춘다.
                // 스킵하고 그냥 반환하면 클라이언트가 PENDING에 갇힌다.
                markCompletedQuietly(event, findIssuedCouponId(event));
                return; // 자동 커밋으로 처리됨
            }

            // 2단계: 발급 수량 원자적 증가 (총량 미만일 때만)
            // 과거에는 이 단계가 없어 비동기 발급분이 issued_quantity에 반영되지 않았고,
            // 동기 발급 API와 Redis 재고 적재가 실제보다 많은 잔여 수량을 보고 총량을 넘겨 발급했다.
            if (!couponRepository.increaseIssuedQuantity(event.couponId())) {
                // Redis 판정은 통과했지만 DB 기준으로 소진됨 (Redis 재고가 실제보다 많았던 경우).
                // 재시도해도 결과가 같으므로 예외를 던지지 않고 실패로 확정한다.
                log.warn("⛔ DB 기준 쿠폰 소진으로 발급 실패: couponId={}, userId={}, eventId={}",
                        event.couponId(), event.userId(), event.eventId());
                markFailedQuietly(event, "선착순 쿠폰이 모두 소진되었습니다.");
                return;
            }

            // 3단계: DB에 쿠폰 발급 정보 영속화
            UserCoupon userCoupon = new UserCoupon(event.userId(), event.couponId());
            UserCoupon savedUserCoupon = userCouponRepository.save(userCoupon);

            log.info("✅ 쿠폰 발급 완료: " +
                    "userCouponId={}, couponId={}, userId={}, eventId={}",
                    savedUserCoupon.getId(), event.couponId(), event.userId(), event.eventId());

            // 4단계: 요청 상태를 COMPLETED로 전이 (폴링 API가 완료를 볼 수 있게)
            markCompletedQuietly(event, savedUserCoupon.getId());

            // 5단계: 처리 완료 로그 (모니터링용)
            logProcessingMetrics(event, partition, offset);

            // 성공 시 자동 커밋으로 처리 (Spring Boot 기본 방식)

        } catch (Exception e) {
            log.error("💥 쿠폰 발급 처리 실패: " +
                    "eventId={}, couponId={}, userId={}, partition={}, offset={}",
                    event.eventId(), event.couponId(), event.userId(), partition, offset, e);

            // 클라이언트가 PENDING에 무한정 갇히지 않도록 실패를 남긴다.
            // 재시도로 이후 성공하면 COMPLETED로 다시 덮인다.
            if (event.requestId() != null) {
                try {
                    redisCouponService.markRequestFailed(event.requestId(), "쿠폰 발급 처리에 실패했습니다.");
                } catch (Exception statusError) {
                    log.warn("실패 상태 기록 실패: requestId={}", event.requestId(), statusError);
                }
            }

            // Spring Kafka의 기본 재시도 메커니즘에 의해 자동 재시도
            // 최종 실패 시 DLQ(Dead Letter Queue)로 이동 예정
            throw new RuntimeException("쿠폰 발급 처리 실패", e);
        }
    }

    /**
     * 중복 발급 체크 (멱등성 보장)
     * 
     * 쿠폰ID + 유저ID로 중복 방지
     * 이미 발급받은 사용자면 '있어'라고 단순 응답
     */
    private boolean isAlreadyIssued(Long couponId, Long userId) {
        return userCouponRepository.existsByUserIdAndCouponId(userId, couponId);
    }

    /**
     * 요청 상태를 완료로 전이한다.
     *
     * 상태 갱신 실패가 쿠폰 발급 자체를 되돌리면 안 되므로 예외를 삼킨다.
     * (DB 발급은 이미 확정된 사실이고, 여기서 예외를 던지면 Kafka 재시도로
     *  이미 발급된 건이 계속 재처리된다)
     */
    private void markFailedQuietly(CouponIssueEvent event, String reason) {
        if (event.requestId() == null) {
            return;
        }
        try {
            redisCouponService.markRequestFailed(event.requestId(), reason);
        } catch (Exception e) {
            log.warn("실패 상태 기록 실패: requestId={}", event.requestId(), e);
        }
    }

    private void markCompletedQuietly(CouponIssueEvent event, Long issuedCouponId) {
        if (event.requestId() == null) {
            return; // 상태 추적 대상이 아닌 이벤트
        }
        try {
            redisCouponService.markRequestCompleted(event.requestId(), issuedCouponId);
        } catch (Exception e) {
            log.warn("요청 상태 갱신 실패(발급은 완료됨): requestId={}, userCouponId={}",
                    event.requestId(), issuedCouponId, e);
        }
    }

    /**
     * 이미 발급된 건의 userCouponId를 조회한다. 없으면 null.
     */
    private Long findIssuedCouponId(CouponIssueEvent event) {
        return userCouponRepository.findByUserIdAndCouponId(event.userId(), event.couponId())
                .map(UserCoupon::getId)
                .orElse(null);
    }

    /**
     * Consumer 성능 모니터링 로그
     * 
     * "Consumer Lag 모니터링 필수"
     */
    private void logProcessingMetrics(CouponIssueEvent event, int partition, long offset) {
        long processingDelay = System.currentTimeMillis() -
                event.occurredAt().atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli();

        if (processingDelay > 1000) { // 1초 이상 지연 시 경고
            log.warn("🐌 Consumer 지연 감지: {}ms, partition={}, offset={}, eventId={}",
                    processingDelay, partition, offset, event.eventId());
        }

        log.debug("📊 처리 완료: partition={}, offset={}, delay={}ms",
                partition, offset, processingDelay);
    }
}