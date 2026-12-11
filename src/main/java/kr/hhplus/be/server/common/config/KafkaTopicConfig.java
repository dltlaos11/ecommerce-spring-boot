package kr.hhplus.be.server.common.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.kafka.config.TopicBuilder;

/**
 * Kafka 토픽 사전 생성
 *
 * 자동 생성(auto.create.topics.enable)에 맡기면 파티션이 1개로 만들어져
 * listener의 concurrency를 올려도 컨슈머 하나만 일하게 된다.
 * 파티션 수 = 해당 토픽의 최대 병렬 처리 수이므로 명시적으로 선언한다.
 *
 * replicas=1: 단일 브로커 로컬 환경 기준.
 * 운영에서는 고가용성을 위해 3 이상 + min.insync.replicas 설정이 필요하다.
 */
@Configuration
@Profile("!test") // 테스트 환경에는 브로커가 없다
public class KafkaTopicConfig {

    private static final int PARTITION_COUNT = 3;
    private static final short REPLICA_COUNT = 1;

    @Bean
    public NewTopic couponIssueTopic() {
        return TopicBuilder.name(KafkaTopics.COUPON_ISSUE)
                .partitions(PARTITION_COUNT)
                .replicas(REPLICA_COUNT)
                .build();
    }

    @Bean
    public NewTopic orderCompletedTopic() {
        return TopicBuilder.name(KafkaTopics.ORDER_COMPLETED)
                .partitions(PARTITION_COUNT)
                .replicas(REPLICA_COUNT)
                .build();
    }

    /**
     * DLT는 원본과 같은 파티션 번호로 보내므로(KafkaErrorHandlingConfiguration) 파티션 수를 원본과 맞춘다.
     * 자동 생성에 맡기면 파티션 1개로 만들어져, 원본 파티션 1·2의 실패 메시지는 보낼 곳이 없다.
     */
    @Bean
    public NewTopic couponIssueDltTopic() {
        return TopicBuilder.name(KafkaTopics.COUPON_ISSUE_DLT)
                .partitions(PARTITION_COUNT)
                .replicas(REPLICA_COUNT)
                .build();
    }

    @Bean
    public NewTopic orderCompletedDltTopic() {
        return TopicBuilder.name(KafkaTopics.ORDER_COMPLETED_DLT)
                .partitions(PARTITION_COUNT)
                .replicas(REPLICA_COUNT)
                .build();
    }

    @Bean
    public NewTopic generalEventsTopic() {
        return TopicBuilder.name(KafkaTopics.GENERAL_EVENTS)
                .partitions(PARTITION_COUNT)
                .replicas(REPLICA_COUNT)
                .build();
    }
}
