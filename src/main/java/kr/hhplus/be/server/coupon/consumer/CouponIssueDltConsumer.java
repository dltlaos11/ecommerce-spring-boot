package kr.hhplus.be.server.coupon.consumer;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import kr.hhplus.be.server.common.config.KafkaTopics;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.event.CouponIssueEvent;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import kr.hhplus.be.server.coupon.service.RedisCouponService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 쿠폰 발급 DLT 컨슈머 (보상)
 *
 * 재시도를 모두 실패해 coupon-issue.DLT로 온 메시지는, Redis에서는 당첨(재고 −1, 발급 기록 추가)됐지만
 * DB에는 저장되지 않은 발급이다. 그대로 두면 재고 1개가 사라지고 사용자는 재요청도 못 한다.
 * 그래서 Redis 선점을 되돌리고 요청 상태를 FAILED로 바꿔, 사용자가 다시 시도할 수 있게 한다.
 *
 * DLT는 "실패를 잃지 않게 보관하는 곳"이고, 보관한 메시지로 무엇을 할지는 토픽마다 정한다.
 * 쿠폰은 보상, 주문(데이터 플랫폼)은 알림 후 재처리 대상(DltMonitoringConsumer).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CouponIssueDltConsumer {

    private final UserCouponRepository userCouponRepository;
    private final RedisCouponService redisCouponService;

    @KafkaListener(topics = KafkaTopics.COUPON_ISSUE_DLT, groupId = "coupon-issue-dlt-group")
    public void handle(
            @Payload CouponIssueEvent event,
            @Header(name = KafkaHeaders.RECEIVED_PARTITION) int partition,
            @Header(name = KafkaHeaders.OFFSET) long offset) {

        log.error("🚨 [DLT] 쿠폰 발급 최종 실패: eventId={}, couponId={}, userId={}, partition={}, offset={}",
                event.eventId(), event.couponId(), event.userId(), partition, offset);

        // 마지막 실패가 DB 커밋 이후(상태 갱신 등)에 났을 수도 있다. 실제로 발급됐다면 되돌리면 안 된다.
        Long issuedCouponId = userCouponRepository.findByUserIdAndCouponId(event.userId(), event.couponId())
                .map(UserCoupon::getId)
                .orElse(null);
        if (issuedCouponId != null) {
            log.warn("[DLT] DB에는 발급돼 있어 보상하지 않음: couponId={}, userId={}, userCouponId={}",
                    event.couponId(), event.userId(), issuedCouponId);
            markRequest(event, () -> redisCouponService.markRequestCompleted(event.requestId(), issuedCouponId));
            return;
        }

        // Redis 오류는 던져서 재시도한다. 보상이 끝내 실패하면 로그만 남는다(DLT를 다시 DLT로 보내지 않음).
        redisCouponService.compensateFailedIssue(event.couponId(), event.userId());
        markRequest(event, () -> redisCouponService.markRequestFailed(event.requestId(),
                "쿠폰 발급 처리에 실패했습니다. 다시 시도해 주세요."));
    }

    private void markRequest(CouponIssueEvent event, Runnable update) {
        if (event.requestId() == null) {
            return;
        }
        try {
            update.run();
        } catch (Exception e) {
            log.warn("[DLT] 요청 상태 갱신 실패: requestId={}", event.requestId(), e);
        }
    }
}
