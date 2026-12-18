package kr.hhplus.be.server.coupon.event;

import java.time.LocalDateTime;

import kr.hhplus.be.server.common.event.DomainEvent;
import lombok.Builder;

/**
 * 쿠폰 발급 이벤트
 * 
 * - Redis로 빠른 선착순 제어 완료 후 Kafka로 안정적 발급 처리
 * - 멱등성 보장을 위한 eventId 포함
 * - 쿠폰별 순서 보장을 위한 쿠폰ID 파티션 키 사용
 */
@Builder
public record CouponIssueEvent(
        String eventId,
        Long couponId,
        Long userId,
        String requestId,
        LocalDateTime issuedAt,
        LocalDateTime occurredAt) implements DomainEvent {

    public static CouponIssueEvent create(Long couponId, Long userId, String requestId) {
        LocalDateTime now = LocalDateTime.now();
        return CouponIssueEvent.builder()
                .eventId(java.util.UUID.randomUUID().toString())
                .couponId(couponId)
                .userId(userId)
                .requestId(requestId)
                .issuedAt(now)
                .occurredAt(now)
                .build();
    }

    @Override
    public String getEventType() {
        return "COUPON_ISSUED";
    }

    @Override
    public String getAggregateId() {
        return couponId.toString();
    }

    /**
     * 사용자 기준 키.
     *
     * 과거에는 coupon:{couponId}였다. 선착순 쿠폰은 인기 쿠폰 하나에 요청이 몰리는데, 같은 쿠폰이 전부
     * 한 파티션에 쌓여 컨슈머 3개 중 1개만 일했다(실측: 쿠폰 하나에 30건 → 30건 모두 파티션 0).
     * 선착순 판정은 Redis에서 이미 끝났으므로 Kafka에서 쿠폰별 순서를 지킬 필요가 없다.
     * 사용자 기준으로 묶으면 같은 사용자의 재전달 메시지끼리는 한 컨슈머가 순서대로 처리한다.
     */
    @Override
    public String getPartitionKey() {
        return "user:" + userId;
    }

    @Override
    public LocalDateTime getOccurredAt() {
        return occurredAt;
    }

    @Override
    public String getEventId() {
        return eventId;
    }
}