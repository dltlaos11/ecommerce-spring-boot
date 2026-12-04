package kr.hhplus.be.server.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

import kr.hhplus.be.server.common.event.DomainEvent;
import kr.hhplus.be.server.common.event.EventPublisher;
import kr.hhplus.be.server.order.event.OrderDataPlatformEvent;

@ExtendWith(MockitoExtension.class)
@DisplayName("Outbox 발행기")
class OutboxRelayTest {

    @Mock
    private OutboxEventRepository outboxEventRepository;
    @Mock
    private EventPublisher eventPublisher;

    // Spring Boot의 ObjectMapper와 같은 설정. 이벤트의 getter(eventType 등)도 직렬화되므로
    // 되살릴 때 모르는 필드를 무시해야 한다(Boot 기본값).
    private final ObjectMapper objectMapper = new ObjectMapper()
            .registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    private OutboxRelay relay;

    @BeforeEach
    void setUp() {
        relay = new OutboxRelay(outboxEventRepository, eventPublisher, objectMapper);
    }

    @Test
    @DisplayName("PENDING 이벤트를 원래 타입으로 되살려 발행하고 SENT로 바꾼다")
    void 발행하고_SENT로_바꾼다() throws Exception {
        OutboxEvent first = outbox("e-1", 1L);
        OutboxEvent second = outbox("e-2", 2L);
        when(outboxEventRepository.lockPendingBatch(OutboxRelay.BATCH_SIZE)).thenReturn(List.of(first, second));

        int sent = relay.relayBatch();

        assertThat(sent).isEqualTo(2);
        assertThat(first.getStatus()).isEqualTo(OutboxEvent.Status.SENT);
        assertThat(second.getStatus()).isEqualTo(OutboxEvent.Status.SENT);
        verify(eventPublisher, times(2)).publishEvent(any(OrderDataPlatformEvent.class));
    }

    @Test
    @DisplayName("발행이 실패하면 그 묶음은 멈추고, 실패한 이벤트와 뒤 이벤트는 PENDING으로 남는다")
    void 실패하면_멈추고_PENDING으로_남긴다() throws Exception {
        OutboxEvent first = outbox("e-1", 1L);
        OutboxEvent second = outbox("e-2", 2L);
        when(outboxEventRepository.lockPendingBatch(OutboxRelay.BATCH_SIZE)).thenReturn(List.of(first, second));
        doThrow(new RuntimeException("Kafka 장애")).when(eventPublisher).publishEvent(any(DomainEvent.class));

        int sent = relay.relayBatch();

        assertThat(sent).isZero();
        assertThat(first.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);
        assertThat(first.getAttempts()).isEqualTo(1);
        assertThat(first.getLastError()).contains("Kafka 장애");
        assertThat(second.getAttempts()).isZero(); // 시도조차 하지 않음 (건마다 3초씩 기다리지 않게)
        verify(eventPublisher, times(1)).publishEvent(any(DomainEvent.class));
    }

    private OutboxEvent outbox(String eventId, Long orderId) throws Exception {
        OrderDataPlatformEvent event = new OrderDataPlatformEvent(eventId, orderId, 1L, 10_000L, "COMPLETED",
                List.of(new OrderDataPlatformEvent.OrderItemData(100L, "상품", 1, 10_000L, 10_000L)),
                LocalDateTime.now());
        return new OutboxEvent(eventId, event.getEventType(), OrderDataPlatformEvent.class.getName(),
                event.getAggregateId(), objectMapper.writeValueAsString(event));
    }
}
