package kr.hhplus.be.server.common.outbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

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
        // 콜백을 그대로 실행하는 TransactionTemplate (트랜잭션 매니저는 목)
        TransactionTemplate transactionTemplate = new TransactionTemplate(mock(PlatformTransactionManager.class));
        relay = new OutboxRelay(outboxEventRepository, eventPublisher, objectMapper, transactionTemplate);
    }

    @Test
    @DisplayName("점유한 이벤트를 원래 타입으로 되살려 발행하고, 성공한 것만 SENT로 기록한다")
    void 점유하고_발행하고_SENT로_기록한다() throws Exception {
        when(outboxEventRepository.lockPendingBatch(any(LocalDateTime.class), anyInt()))
                .thenReturn(List.of(outbox(1L, "e-1"), outbox(2L, "e-2")));

        int sent = relay.relayBatch();

        assertThat(sent).isEqualTo(2);
        verify(outboxEventRepository).lease(eq(List.of(1L, 2L)), any(LocalDateTime.class));
        verify(eventPublisher, times(2)).publishEvent(any(OrderDataPlatformEvent.class));
        verify(outboxEventRepository).markSent(eq(List.of(1L, 2L)), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("발행이 실패하면 그 묶음은 멈추고, 실패한 것은 시도 횟수를 기록하고 나머지는 점유를 푼다")
    void 실패하면_멈추고_점유를_푼다() throws Exception {
        when(outboxEventRepository.lockPendingBatch(any(LocalDateTime.class), anyInt()))
                .thenReturn(List.of(outbox(1L, "e-1"), outbox(2L, "e-2"), outbox(3L, "e-3")));
        doThrow(new RuntimeException("Kafka 장애")).when(eventPublisher).publishEvent(any(DomainEvent.class));

        int sent = relay.relayBatch();

        assertThat(sent).isZero();
        verify(eventPublisher, times(1)).publishEvent(any(DomainEvent.class)); // 건마다 3초씩 기다리지 않게
        verify(outboxEventRepository).markFailedAttempt(eq(1L), contains("Kafka 장애"));
        verify(outboxEventRepository).release(List.of(2L, 3L));
        verify(outboxEventRepository, never()).markSent(anyList(), any(LocalDateTime.class));
    }

    @Test
    @DisplayName("보낼 것이 없으면 아무것도 하지 않는다")
    void 보낼_것이_없으면_아무것도_안_한다() {
        when(outboxEventRepository.lockPendingBatch(any(LocalDateTime.class), anyInt())).thenReturn(List.of());

        assertThat(relay.relayBatch()).isZero();
        verify(outboxEventRepository, never()).lease(anyList(), any(LocalDateTime.class));
    }

    private OutboxEvent outbox(Long id, String eventId) throws Exception {
        OrderDataPlatformEvent event = new OrderDataPlatformEvent(eventId, id, 1L, 10_000L, "COMPLETED",
                List.of(new OrderDataPlatformEvent.OrderItemData(100L, "상품", 1, 10_000L, 10_000L)),
                LocalDateTime.now());
        OutboxEvent outboxEvent = new OutboxEvent(eventId, event.getEventType(), OrderDataPlatformEvent.class.getName(),
                event.getAggregateId(), objectMapper.writeValueAsString(event));
        ReflectionTestUtils.setField(outboxEvent, "id", id);
        return outboxEvent;
    }
}
