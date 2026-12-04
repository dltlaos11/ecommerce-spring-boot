package kr.hhplus.be.server.common.event;

import org.springframework.context.annotation.Profile;
import java.util.concurrent.TimeUnit;

import org.springframework.context.annotation.Primary;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.kafka.support.SendResult;
import org.springframework.messaging.Message;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.stereotype.Component;

import kr.hhplus.be.server.common.config.KafkaTopics;
import kr.hhplus.be.server.common.exception.BusinessException;
import kr.hhplus.be.server.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Kafka 기반 이벤트 발행 구현체
 * 
 * - 동기 전송: 결과를 기다려 실패를 호출자에게 알린다 (쿠폰 요청은 실패 시 Redis 보상 + 503,
 *   Outbox 발행기는 실패 시 PENDING으로 두고 재시도)
 * - 멱등성 보장을 위한 이벤트 ID 포함
 */
@Slf4j
@Component
@Profile("!test") // 테스트 환경에는 브로커가 없으므로 SpringEventPublisher로 대체
@RequiredArgsConstructor
@Primary
public class KafkaEventPublisher implements EventPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    @Override
    public void publishEvent(DomainEvent event) {
        log.info("🎯 Kafka 즉시 이벤트 발행: type={}, eventId={}, aggregateId={}",
                event.getEventType(), event.getEventId(), event.getAggregateId());

        sendToKafka(event);
    }

    /**
     * 실제 Kafka 전송 로직 (발송 보장 개선)
     *
     * 피드백 반영:
     * - KafkaTemplate.send는 CompletableFuture를 리턴하므로 발송을 보장하지 않음
     * - 동기 전송 또는 콜백을 통한 결과 처리로 발송 보장
     */
    private void sendToKafka(DomainEvent event) {
        try {
            String topicName = generateTopicName(event.getEventType());
            String partitionKey = generatePartitionKey(event);

            // Kafka 메시지 구성 (메타데이터 포함)
            Message<DomainEvent> message = MessageBuilder
                    .withPayload(event)
                    .setHeader(KafkaHeaders.TOPIC, topicName)
                    .setHeader(KafkaHeaders.KEY, partitionKey)
                    .setHeader("eventId", event.getEventId())
                    .setHeader("eventType", event.getEventType())
                    .setHeader("aggregateId", event.getAggregateId())
                    .setHeader("occurredOn", event.getOccurredAt().toString())
                    .build();

            // 동기 전송으로 발송 보장 (타임아웃 5초)
            SendResult<String, Object> result = kafkaTemplate.send(message)
                    .get(5, TimeUnit.SECONDS);

            log.info("✅ Kafka 발행 성공: topic={}, partition={}, offset={}, key={}, eventId={}",
                    topicName,
                    result.getRecordMetadata().partition(),
                    result.getRecordMetadata().offset(),
                    partitionKey,
                    event.getEventId());

        } catch (Exception e) {
            log.error("💥 Kafka 발행 실패: eventType={}, eventId={}",
                    event.getEventType(), event.getEventId(), e);

            // 발송 실패 시 예외 발생 (상위 서비스에서 처리)
            // 서버 버그(500)가 아니라 의존 시스템 장애(503)로 구분해, 클라이언트가 재시도할 수 있게 한다
            throw new BusinessException(ErrorCode.EVENT_PUBLISH_FAILED,
                    "Kafka 이벤트 발행 실패: " + e.getMessage(), e);
        }
    }

    /**
     * 이벤트 타입에 따른 토픽명 생성
     */
    private String generateTopicName(String eventType) {
        return switch (eventType) {
            case "ORDER_COMPLETED", "ORDER_COMPLETED_FOR_DATA_PLATFORM" -> KafkaTopics.ORDER_COMPLETED;
            case "COUPON_ISSUED" -> KafkaTopics.COUPON_ISSUE;
            case "USER_ACTIVITY" -> KafkaTopics.USER_ACTIVITY;
            case "BALANCE_CHARGED" -> KafkaTopics.BALANCE_ACTIVITY;
            case "PRODUCT_STOCK_CHANGED" -> KafkaTopics.PRODUCT_ACTIVITY;
            default -> KafkaTopics.GENERAL_EVENTS;
        };
    }

    /**
     * 파티션 키는 이벤트가 정한다 (DomainEvent.getPartitionKey).
     * 공통 발행기가 이벤트 타입별로 키를 정하면, 키를 만들려고 각 도메인의 이벤트 클래스를 알아야 한다.
     *
     * 주의: null 키는 라운드로빈이 아니다. Kafka 2.4+ 기본 파티셔너는 Sticky 방식이라
     * 배치가 찰 때까지 한 파티션에 몰아서 보낸다. 트래픽이 적으면 전부 한 파티션에 쌓이고,
     * 부하가 걸려 배치가 자주 교체될 때 비로소 파티션에 고르게 분산된다.
     */
    private String generatePartitionKey(DomainEvent event) {
        return event.getPartitionKey();
    }

}