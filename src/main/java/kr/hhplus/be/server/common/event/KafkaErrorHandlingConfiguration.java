package kr.hhplus.be.server.common.event;

import org.apache.kafka.common.TopicPartition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

import kr.hhplus.be.server.common.config.KafkaTopics;
import lombok.extern.slf4j.Slf4j;

/**
 * Kafka 에러 처리 설정
 *
 * 프로듀서·컨슈머·리스너 컨테이너는 Spring Boot 자동 설정이 application-*.yml의 spring.kafka.*로 만든다.
 * 과거에는 이 클래스가 ProducerFactory·ConsumerFactory·KafkaTemplate·컨테이너 팩토리를 코드로 직접 만들어서,
 * YAML의 spring.kafka.* 설정(전송 대기 시간, 커밋 방식, 신뢰 패키지 등)이 전부 무시됐다.
 * (실측: max.block.ms를 3초로 설정했는데 Kafka 장애 시 기본값 60초 동안 요청이 묶였다)
 * 이제 설정의 출처는 YAML 하나다.
 *
 * 여기서는 에러 핸들러만 정의한다. Boot의 컨테이너 팩토리가 이 빈을 자동으로 연결한다.
 */
@Slf4j
@Configuration
@EnableKafka
public class KafkaErrorHandlingConfiguration {

    /**
     * 리스너 처리 실패 시 1초 간격으로 3번 재시도하고, 그래도 실패하면 {토픽}.DLT로 보낸다.
     *
     * 과거에는 DLT가 없어 재시도를 모두 실패한 메시지는 로그만 남고 버려졌다(오프셋은 커밋되어 LAG 0).
     * DLT에 보관하면 원인을 고친 뒤 재처리하거나, 쿠폰처럼 앞 단계를 되돌리는 보상을 할 수 있다.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler(KafkaOperations<Object, Object> kafkaTemplate) {
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(
                deadLetterRecoverer(kafkaTemplate), new FixedBackOff(1000L, 3L));

        // 잘못된 입력은 재시도해도 결과가 같으므로 바로 DLT로
        errorHandler.addNotRetryableExceptions(IllegalArgumentException.class);

        log.info("🔧 Kafka Error Handler 설정 완료 - 재시도 3회, 백오프 1초, 최종 실패 시 {토픽}{}", KafkaTopics.DLT_SUFFIX);
        return errorHandler;
    }

    /**
     * 원래 토픽과 같은 파티션 번호의 {토픽}.DLT로 보낸다 (DLT 토픽은 원본과 같은 파티션 수로 만든다).
     *
     * DLT를 처리하다 실패한 메시지는 다시 DLT로 보내지 않는다(목적지 null = 보내지 않음).
     * {토픽}.DLT.DLT가 생기는 순환을 막고, 실패는 로그로 남긴다. 원본 메시지는 DLT 토픽에 그대로 남아 있다.
     */
    static DeadLetterPublishingRecoverer deadLetterRecoverer(KafkaOperations<Object, Object> kafkaTemplate) {
        return new DeadLetterPublishingRecoverer(kafkaTemplate, (record, exception) -> {
            if (record.topic().endsWith(KafkaTopics.DLT_SUFFIX)) {
                log.error("💀 DLT 처리 실패 - 다시 DLT로 보내지 않음: topic={}, partition={}, offset={}",
                        record.topic(), record.partition(), record.offset(), exception);
                return null;
            }
            log.error("📮 재시도 소진 - DLT로 이동: topic={}, partition={}, offset={}",
                    record.topic(), record.partition(), record.offset(), exception);
            return new TopicPartition(record.topic() + KafkaTopics.DLT_SUFFIX, record.partition());
        });
    }
}
