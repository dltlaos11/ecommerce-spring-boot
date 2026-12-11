package kr.hhplus.be.server.common.event;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import kr.hhplus.be.server.common.config.KafkaTopics;
import lombok.extern.slf4j.Slf4j;

/**
 * 주문 완료(데이터 플랫폼 전송) DLT 모니터링 Consumer
 *
 * - 재시도를 모두 실패한 주문 이벤트를 알린다. 메시지는 DLT 토픽에 남아 있어 원인을 고친 뒤 재처리할 수 있다
 * - 실무에서는 슬랙 알림, 대시보드 연동 등으로 확장
 * - 쿠폰 DLT는 보상이 필요해 쿠폰 쪽에서 따로 처리한다 (CouponIssueDltConsumer)
 */
@Slf4j
@Component
public class DltMonitoringConsumer {

    /**
     * 주문 완료 실패 메시지 모니터링
     */
    @KafkaListener(topics = KafkaTopics.ORDER_COMPLETED_DLT, groupId = "dlt-monitoring-group")
    public void handleOrderCompletedDlt(
            @Payload Object failedMessage,
            @Header(name = KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(name = KafkaHeaders.RECEIVED_KEY, required = false) String key,
            @Header(name = KafkaHeaders.RECEIVED_PARTITION) int partition,
            @Header(name = KafkaHeaders.OFFSET) long offset) {

        log.error("🚨 주문 완료 처리 실패 메시지 감지 [DLT]:");
        log.error("  - Topic: {}", topic);
        log.error("  - Key: {}", key);
        log.error("  - Partition: {}, Offset: {}", partition, offset);
        log.error("  - Message: {}", failedMessage);

        sendAlert("주문 완료 처리 실패", failedMessage, topic, key);
    }

    /**
     * 알림 발송 (Mock 구현)
     * 실무에서는 슬랙, 이메일, SMS 등으로 확장
     */
    private void sendAlert(String alertType, Object message, String topic, String key) {
        log.warn("📢 [알림] {}: topic={}, key={}, message={}",
                alertType, topic, key, message);

        // 실제 구현 예시:
        // slackService.sendAlert(alertType, message);
        // emailService.sendFailureNotification(alertType, message);
        // metricsService.incrementFailureCounter(topic);
    }
}