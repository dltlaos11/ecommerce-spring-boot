package kr.hhplus.be.server.coupon.consumer;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.dto.AsyncIssueResult;
import kr.hhplus.be.server.coupon.event.CouponIssueEvent;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import kr.hhplus.be.server.coupon.service.CouponService;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 쿠폰 발급 Kafka Consumer
 * 
 * - 멱등성 보장: 중복 발급 조회 (쿠폰ID + 유저ID) + 유니크 제약 위반을 '이미 발급됨'으로 해석
 * - DB 영속화: CouponService.confirmAsyncIssue (트랜잭션은 그 안에서만)
 * - 에러 처리: 장애성 예외만 던져 재시도에 맡김
 * 
 * -> Consumer에서 비즈니스 멱등성을 직접 구현해야 함
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponIssueConsumer {

    /** DB 확정은 동기 발급과 같은 서비스·쿼리를 쓴다 (과거엔 컨슈머가 발급 로직을 따로 갖고 있어 수량이 어긋났다) */
    private final CouponService couponService;
    private final TransactionTemplate transactionTemplate;
    private final UserCouponRepository userCouponRepository;

    /**
     * 요청 상태(coupon:request:*) 전이용.
     * DB 영속화 후 COMPLETED로 바꿔주지 않으면 폴링 API가 영원히 PENDING을 반환한다.
     */
    private final RedisCouponService redisCouponService;

    /**
     * 쿠폰 발급 이벤트 처리
     * 
     * 파티션 전략: 사용자 기준 키 (CouponIssueEvent.getPartitionKey)
     * - 선착순은 Redis에서 이미 결정됐으므로 쿠폰별 순서가 필요 없다
     * - 인기 쿠폰 하나의 요청이 여러 파티션으로 퍼져 컨슈머 여러 개가 함께 처리한다
     */
    @KafkaListener(topics = "${kafka.topics.coupon-issue}", groupId = "${kafka.consumer-groups.coupon-issue}", concurrency = "${app.kafka.listeners.coupon-issue.concurrency:3}")
    public void handleCouponIssue(
            @Payload CouponIssueEvent event,
            @Header(name = KafkaHeaders.RECEIVED_KEY) String key,
            @Header(name = KafkaHeaders.RECEIVED_PARTITION) int partition,
            @Header(name = KafkaHeaders.OFFSET) long offset,
            @Header(name = "eventId", required = false) String eventId) {

        log.info("📥 쿠폰 발급 이벤트 수신: " +
                "eventId={}, couponId={}, userId={}, partition={}, offset={}",
                event.eventId(), event.couponId(), event.userId(), partition, offset);

        // 컨슈머는 UseCase처럼 작업의 진입점이라 여기서 트랜잭션을 연다. DB 확정만 감싼다.
        // 해석은 트랜잭션 밖에서 해야, 유니크 제약 위반으로 롤백된 뒤 그 결과를 '이미 발급됨'으로 바꿀 수 있다.
        AsyncIssueResult result;
        try {
            result = transactionTemplate.execute(status ->
                    couponService.confirmAsyncIssue(event.couponId(), event.userId()));
        } catch (DataIntegrityViolationException e) {
            result = resolveIntegrityViolation(event, e);
        } catch (Exception e) {
            log.error("💥 쿠폰 발급 처리 실패: " +
                    "eventId={}, couponId={}, userId={}, partition={}, offset={}",
                    event.eventId(), event.couponId(), event.userId(), partition, offset, e);

            // 클라이언트가 PENDING에 무한정 갇히지 않도록 실패를 남긴다.
            // 재시도로 이후 성공하면 COMPLETED로 다시 덮인다.
            markFailedQuietly(event, "쿠폰 발급 처리에 실패했습니다.");

            // Spring Kafka의 기본 재시도 메커니즘에 의해 자동 재시도
            throw new RuntimeException("쿠폰 발급 처리 실패", e);
        }

        switch (result.outcome()) {
            case ISSUED -> {
                log.info("✅ 쿠폰 발급 완료: userCouponId={}, couponId={}, userId={}, eventId={}",
                        result.userCouponId(), event.couponId(), event.userId(), event.eventId());
                markCompletedQuietly(event, result.userCouponId());
                logProcessingMetrics(event, partition, offset);
            }
            case ALREADY_ISSUED -> {
                // 재전달된 메시지. 요청 상태도 완료로 맞춘다 (그냥 반환하면 클라이언트가 PENDING에 갇힌다).
                log.info("⚠️ 이미 발급된 쿠폰 스킵: couponId={}, userId={}, eventId={}",
                        event.couponId(), event.userId(), event.eventId());
                markCompletedQuietly(event, result.userCouponId());
            }
            case EXHAUSTED -> {
                // 재시도해도 결과가 같으므로 예외를 던지지 않고 실패로 확정한다.
                log.warn("⛔ DB 기준 쿠폰 소진으로 발급 실패: couponId={}, userId={}, eventId={}",
                        event.couponId(), event.userId(), event.eventId());
                markFailedQuietly(event, "선착순 쿠폰이 모두 소진되었습니다.");
            }
        }
    }

    /**
     * 유니크 제약 위반을 해석한다.
     *
     * 동시에 재전달된 같은 메시지를 다른 처리가 먼저 커밋한 경우다. 즉 실패가 아니라 '이미 발급됨'이다.
     * 과거에는 이를 일반 실패로 처리해 요청 상태를 FAILED로 덮고 재시도를 일으켰다.
     *
     * DataIntegrityViolationException은 유니크 외의 제약(NOT NULL 등) 위반도 포함하므로,
     * 실제로 발급 행이 있는지 확인한 뒤에만 성공으로 본다. 없으면 진짜 장애이므로 재시도에 맡긴다.
     */
    private AsyncIssueResult resolveIntegrityViolation(CouponIssueEvent event, DataIntegrityViolationException e) {
        Long issuedCouponId = findIssuedCouponId(event);
        if (issuedCouponId == null) {
            log.error("💥 제약 위반이지만 발급 행이 없음: couponId={}, userId={}, eventId={}",
                    event.couponId(), event.userId(), event.eventId(), e);
            markFailedQuietly(event, "쿠폰 발급 처리에 실패했습니다.");
            throw new RuntimeException("쿠폰 발급 처리 실패", e);
        }
        log.info("⚠️ 동시 재전달로 유니크 제약 위반 → 이미 발급됨으로 처리: couponId={}, userId={}, eventId={}",
                event.couponId(), event.userId(), event.eventId());
        return AsyncIssueResult.alreadyIssued(issuedCouponId);
    }

    /**
     * 요청 상태를 실패로 전이한다. 상태 기록 실패가 처리 흐름을 바꾸지 않도록 예외를 삼킨다.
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

    /**
     * 요청 상태를 완료로 전이한다.
     *
     * 상태 갱신 실패가 쿠폰 발급 자체를 되돌리면 안 되므로 예외를 삼킨다.
     * (DB 발급은 이미 확정된 사실이고, 여기서 예외를 던지면 Kafka 재시도로
     *  이미 발급된 건이 계속 재처리된다)
     */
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