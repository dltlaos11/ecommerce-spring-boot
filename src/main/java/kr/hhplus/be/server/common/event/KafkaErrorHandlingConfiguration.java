package kr.hhplus.be.server.common.event;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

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
     * 리스너 처리 실패 시 1초 간격으로 3번 재시도한다.
     *
     * 주의: DLT(Dead Letter Topic)는 아직 설정돼 있지 않다. 재시도를 모두 실패한 메시지는
     * 로그만 남기고 건너뛰며(오프셋 커밋), 다시 처리되지 않는다.
     */
    @Bean
    public DefaultErrorHandler kafkaErrorHandler() {
        DefaultErrorHandler errorHandler = new DefaultErrorHandler(new FixedBackOff(1000L, 3L));

        // 잘못된 입력은 재시도해도 결과가 같으므로 바로 포기
        errorHandler.addNotRetryableExceptions(IllegalArgumentException.class);

        log.info("🔧 Kafka Error Handler 설정 완료 - 재시도 3회, 백오프 1초 (DLT 없음)");
        return errorHandler;
    }
}
