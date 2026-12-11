package kr.hhplus.be.server.common.event;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.concurrent.CompletableFuture;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.support.SendResult;

@DisplayName("DLT 목적지 규칙")
class KafkaErrorHandlingConfigurationTest {

    @SuppressWarnings("unchecked")
    private final KafkaOperations<Object, Object> template = mock(KafkaOperations.class);

    @Test
    @DisplayName("재시도를 소진한 메시지는 원래 토픽.DLT의 같은 파티션으로 보낸다")
    @SuppressWarnings("unchecked")
    void 원래_토픽의_DLT_같은_파티션으로_보낸다() {
        when(template.send(any(ProducerRecord.class)))
                .thenReturn(CompletableFuture.completedFuture(mock(SendResult.class)));
        DeadLetterPublishingRecoverer recoverer = KafkaErrorHandlingConfiguration.deadLetterRecoverer(template);

        recoverer.accept(new ConsumerRecord<>("coupon-issue", 2, 10L, "user:1", "payload"),
                new RuntimeException("DB 저장 실패"));

        ArgumentCaptor<ProducerRecord<Object, Object>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(template).send(sent.capture());
        assertThat(sent.getValue().topic()).isEqualTo("coupon-issue.DLT");
        assertThat(sent.getValue().partition()).isEqualTo(2);
    }

    @Test
    @DisplayName("DLT를 처리하다 실패한 메시지는 다시 DLT로 보내지 않는다 (순환 방지)")
    @SuppressWarnings("unchecked")
    void DLT_처리_실패는_다시_보내지_않는다() {
        DeadLetterPublishingRecoverer recoverer = KafkaErrorHandlingConfiguration.deadLetterRecoverer(template);

        recoverer.accept(new ConsumerRecord<>("coupon-issue.DLT", 0, 3L, "user:1", "payload"),
                new RuntimeException("보상 실패"));

        verify(template, never()).send(any(ProducerRecord.class));
    }
}
