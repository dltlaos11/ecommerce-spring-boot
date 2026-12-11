package kr.hhplus.be.server.external;

import java.time.Duration;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import kr.hhplus.be.server.external.dataplatform.DataPlatformClient;
import kr.hhplus.be.server.external.dataplatform.DataPlatformResponse;
import kr.hhplus.be.server.order.event.OrderDataPlatformEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 주문 완료 이벤트 → 외부 데이터 플랫폼 전송 컨슈머
 *
 * 데이터 플랫폼으로 가는 유일한 경로다. 과거에는 커밋 후 리스너가 직접 호출하는 경로가 하나 더 있어
 * 같은 주문이 두 번 전송됐고, 그 경로는 실패를 로그만 남기고 버렸다.
 *
 * 멱등성: Kafka는 at-least-once라 같은 메시지가 다시 올 수 있다. 전송에 성공한 eventId를 Redis에 기록하고,
 * 다시 오면 건너뛴다. "처리 중" 선점(SET NX)은 쓰지 않는다. 선점한 컨슈머가 죽으면 넘겨받은 컨슈머가
 * 선점 표시를 보고 건너뛰어 메시지가 유실되기 때문이다. 대신 동시에 재전달된 경우 드물게 두 번 전송될 수 있고,
 * 이는 외부 호출이라 완전히 막을 수 없다(eventId를 함께 보내 받는 쪽에서도 거를 수 있게 한다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataPlatformConsumer {

    static final String SENT_KEY_PREFIX = "dataplatform:sent:";

    // Kafka 기본 보관 기간(7일)과 맞춘다. auto.offset.reset=earliest로 다시 읽힐 수 있는 범위다.
    private static final Duration SENT_TTL = Duration.ofDays(7);

    private final DataPlatformClient dataPlatformClient;
    private final StringRedisTemplate redisTemplate;

    // order-completed는 로드밸런싱을 위해 키 없이(null) 발행된다(KafkaEventPublisher.generatePartitionKey).
    // 키 헤더를 필수로 받으면 메서드 호출 자체가 실패해, 재시도 후 모든 주문 이벤트가 버려진다.
    @KafkaListener(topics = "${kafka.topics.order-completed}", groupId = "${kafka.consumer-groups.data-platform}", concurrency = "${app.kafka.listeners.data-platform.concurrency:3}")
    public void handleOrderCompleted(
            @Payload OrderDataPlatformEvent event,
            @Header(name = KafkaHeaders.RECEIVED_KEY, required = false) String key,
            @Header(name = KafkaHeaders.RECEIVED_PARTITION) int partition,
            @Header(name = KafkaHeaders.OFFSET) long offset) {
        log.info("📊 데이터 플랫폼 주문 완료 이벤트 수신: " +
                "eventId={}, orderId={}, partition={}, offset={}",
                event.eventId(), event.orderId(), partition, offset);

        if (isAlreadySent(event.eventId())) {
            log.info("⚠️ 이미 전송된 이벤트 스킵: eventId={}, orderId={}", event.eventId(), event.orderId());
            return;
        }

        log.info("🚀 외부 API 전송: orderId={}, userId={}, amount={}, items={}",
                event.orderId(), event.userId(), event.totalAmount(), event.orderItems().size());

        DataPlatformResponse response = dataPlatformClient.sendEventData(event);
        if (!response.success()) {
            // DefaultErrorHandler가 재시도하고, 끝내 실패하면 DLT로 보낸다.
            throw new IllegalStateException("데이터 플랫폼 전송 실패: " + response.message());
        }

        markSent(event.eventId());
        log.info("✅ 데이터 플랫폼 전송 완료: orderId={}, amount={}", event.orderId(), event.totalAmount());
    }

    /**
     * Redis를 조회하지 못하면 전송한다. 유실보다 중복이 낫다.
     */
    private boolean isAlreadySent(String eventId) {
        try {
            return Boolean.TRUE.equals(redisTemplate.hasKey(SENT_KEY_PREFIX + eventId));
        } catch (Exception e) {
            log.warn("전송 기록 조회 실패, 전송을 진행합니다: eventId={}", eventId, e);
            return false;
        }
    }

    /**
     * 기록에 실패해도 전송은 이미 끝났으므로 예외를 던지지 않는다 (던지면 재시도로 또 전송된다).
     */
    private void markSent(String eventId) {
        try {
            redisTemplate.opsForValue().set(SENT_KEY_PREFIX + eventId, "1", SENT_TTL);
        } catch (Exception e) {
            log.warn("전송 기록 저장 실패(전송은 완료됨): eventId={}", eventId, e);
        }
    }
}
