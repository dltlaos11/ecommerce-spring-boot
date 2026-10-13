package kr.hhplus.be.server.external;

import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import kr.hhplus.be.server.order.event.OrderDataPlatformEvent;
import lombok.extern.slf4j.Slf4j;

/**
 * 외부 데이터 플랫폼 Mock Consumer
 * 
 * - 주문 완료 이벤트를 Kafka로부터 수신
 * - 외부 데이터 플랫폼으로의 데이터 전송 시뮬레이션
 * - 처리 실패 시 예외를 던져 재시도 (멱등성·DLT는 미구현)
 */
@Slf4j
@Component
public class DataPlatformConsumer {

    /**
     * 주문 완료 이벤트 처리
     * 
     * - Consumer는 반드시 멱등성을 보장해야 함
     * - 처리 실패 시 자동 재시도 (Spring Kafka 기본 설정)
     * - 비즈니스 로직은 최대한 단순하게 유지
     */
    // order-completed는 로드밸런싱을 위해 키 없이(null) 발행된다(KafkaEventPublisher.generatePartitionKey).
    // 키 헤더를 필수로 받으면 메서드 호출 자체가 실패해, 재시도 후 모든 주문 이벤트가 버려진다.
    @KafkaListener(topics = "${kafka.topics.order-completed}", groupId = "${kafka.consumer-groups.data-platform}", concurrency = "${app.kafka.listeners.data-platform.concurrency:3}")
    public void handleOrderCompleted(
            @Payload OrderDataPlatformEvent event,
            @Header(name = KafkaHeaders.RECEIVED_KEY, required = false) String key,
            @Header(name = KafkaHeaders.RECEIVED_PARTITION) int partition,
            @Header(name = KafkaHeaders.OFFSET) long offset,
            @Header(name = "eventId", required = false) String eventId) {
        log.info("📊 데이터 플랫폼 주문 완료 이벤트 수신: " +
                "eventId={}, orderId={}, partition={}, offset={}",
                eventId, event.orderId(), partition, offset);

        try {
            // 멱등성(중복 처리 방지)은 아직 구현되지 않았다.
            // Kafka는 at-least-once라 재시도·리밸런싱 시 같은 메시지가 다시 올 수 있으므로,
            // 실제 외부 연동이라면 eventId 기준 중복 체크(Redis SETNX 또는 DB 유니크 키)가 필요하다.
            // 과거의 Mock은 5% 확률로 무작위 스킵해, 정상 주문 이벤트가 실제로 누락됐다.

            // 외부 데이터 플랫폼으로 데이터 전송 시뮬레이션
            sendToDataPlatform(event);

            // 처리 완료 기록 (실무에서는 처리 상태 저장)
            markAsProcessed(eventId, event.orderId());

            log.info("✅ 데이터 플랫폼 전송 완료: orderId={}, amount={}",
                    event.orderId(), event.totalAmount());

        } catch (Exception e) {
            log.error("💥 데이터 플랫폼 처리 실패: eventId={}, orderId={}",
                    eventId, event.orderId(), e);

            // DefaultErrorHandler가 재시도한다(1초 간격 3회).
            // 주의: DLT가 설정돼 있지 않아 최종 실패 메시지는 로그만 남고 버려진다.
            throw new RuntimeException("데이터 플랫폼 처리 실패", e);
        }
    }

    /**
     * 외부 데이터 플랫폼으로 데이터 전송 (Mock)
     */
    private void sendToDataPlatform(OrderDataPlatformEvent event) {
        // 실무에서는 HTTP API 호출이나 다른 메시징 시스템 사용
        log.info("🚀 외부 API 전송 시뮬레이션: " +
                "orderId={}, userId={}, amount={}, items={}",
                event.orderId(), event.userId(),
                event.totalAmount(), event.orderItems().size());

        // API 호출 지연 시뮬레이션 (실제로는 네트워크 I/O)
        simulateApiCall();
    }

    /**
     * API 호출 지연 시뮬레이션
     */
    private void simulateApiCall() {
        try {
            // 100-300ms 랜덤 지연으로 실제 API 호출 시뮬레이션
            Thread.sleep(100 + (long) (Math.random() * 200));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("API 호출 중단됨", e);
        }
    }

    /**
     * 처리 완료 기록 (Mock 구현)
     */
    private void markAsProcessed(String eventId, Long orderId) {
        // Mock: 로그만 남김 (실무에서는 Redis/DB 저장)
        log.debug("📝 처리 완료 기록: eventId={}, orderId={}", eventId, orderId);
    }
}