package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.common.outbox.OutboxEvent;
import kr.hhplus.be.server.common.outbox.OutboxEventRecorder;
import kr.hhplus.be.server.common.outbox.OutboxEventRepository;
import kr.hhplus.be.server.common.outbox.OutboxRelay;
import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.order.application.CreateOrderCommand;
import kr.hhplus.be.server.order.application.CreateOrderUseCase;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.order.dto.OrderResponse;
import kr.hhplus.be.server.order.event.OrderDataPlatformEvent;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.support.TestDataHelper;

/**
 * Outbox 통합 테스트 (실제 MySQL)
 *
 * 테스트 프로파일에는 브로커가 없어 주기 발행기(OutboxRelayScheduler)는 꺼져 있다.
 * 발행 로직(OutboxRelay)은 직접 호출하며, 이때 발행기는 SpringEventPublisher다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class OutboxIntegrationTest {

    @Autowired
    private CreateOrderUseCase createOrderUseCase;
    @Autowired
    private OutboxEventRecorder outboxEventRecorder;
    @Autowired
    private OutboxEventRepository outboxEventRepository;
    @Autowired
    private OutboxRelay outboxRelay;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private TestDataHelper testDataHelper;
    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
    }

    @Test
    @DisplayName("주문하면 같은 트랜잭션으로 주문 항목이 담긴 이벤트가 Outbox에 PENDING으로 기록된다")
    void 주문하면_Outbox에_기록된다() {
        long userId = 9701L;
        testDataHelper.createUserBalanceWithAmount(userId, BigDecimal.valueOf(100_000));
        Product product = testDataHelper.createTestProduct("Outbox 상품", BigDecimal.valueOf(10_000), 10);

        OrderResponse order = createOrderUseCase.execute(new CreateOrderCommand(
                new CreateOrderRequest(userId, List.of(new OrderItemRequest(product.getId(), 2)), null)));

        List<OutboxEvent> events = outboxEventRepository.findAll();
        assertThat(events).hasSize(1);
        OutboxEvent event = events.get(0);
        assertThat(event.getStatus()).isEqualTo(OutboxEvent.Status.PENDING);
        assertThat(event.getAggregateId()).isEqualTo(order.orderId().toString());
        assertThat(event.getEventClass()).isEqualTo(OrderDataPlatformEvent.class.getName());
        assertThat(event.getPayload()).contains("\"productId\":" + product.getId()); // 과거엔 항목이 빈 목록이었다
    }

    @Test
    @DisplayName("트랜잭션이 롤백되면 Outbox 기록도 함께 사라진다")
    void 롤백되면_Outbox_기록도_사라진다() {
        transactionTemplate.executeWithoutResult(status -> {
            outboxEventRecorder.record(sampleEvent("rollback-1"));
            status.setRollbackOnly();
        });

        assertThat(outboxEventRepository.count()).isZero();
    }

    @Test
    @DisplayName("트랜잭션 밖에서 기록하려 하면 거부한다 (비즈니스 데이터와 따로 커밋되면 Outbox의 의미가 없다)")
    void 트랜잭션_밖_기록은_거부한다() {
        assertThatThrownBy(() -> outboxEventRecorder.record(sampleEvent("no-tx-1")))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("발행기는 PENDING을 실제 DB에서 잠그며 읽어 발행하고 SENT로 바꾼다")
    void 발행기는_PENDING을_발행하고_SENT로_바꾼다() {
        transactionTemplate.executeWithoutResult(status -> {
            outboxEventRecorder.record(sampleEvent("relay-1"));
            outboxEventRecorder.record(sampleEvent("relay-2"));
        });

        int sent = outboxRelay.relayBatch();

        assertThat(sent).isEqualTo(2);
        assertThat(outboxEventRepository.countByStatus(OutboxEvent.Status.PENDING)).isZero();
        assertThat(outboxEventRepository.countByStatus(OutboxEvent.Status.SENT)).isEqualTo(2);
        assertThat(outboxRelay.relayBatch()).isZero(); // 다시 돌려도 보낼 것이 없다
    }

    @Test
    @DisplayName("다른 발행기가 점유 중인 이벤트는 건너뛰고, 점유가 만료되면(발행기가 죽은 경우) 다시 가져간다")
    void 점유_중이면_건너뛰고_만료되면_다시_가져간다() {
        transactionTemplate.executeWithoutResult(status -> {
            outboxEventRecorder.record(sampleEvent("lease-1"));
            outboxEventRecorder.record(sampleEvent("lease-2"));
        });
        jdbcTemplate.update("UPDATE outbox_events SET locked_until = ? WHERE event_id = 'lease-1'",
                LocalDateTime.now().plusSeconds(30)); // 다른 발행기가 지금 처리 중
        jdbcTemplate.update("UPDATE outbox_events SET locked_until = ? WHERE event_id = 'lease-2'",
                LocalDateTime.now().minusSeconds(1)); // 점유했던 발행기가 죽어 만료됨

        int sent = outboxRelay.relayBatch();

        assertThat(sent).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM outbox_events WHERE event_id = 'lease-1'", String.class)).isEqualTo("PENDING");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM outbox_events WHERE event_id = 'lease-2'", String.class)).isEqualTo("SENT");
    }

    private OrderDataPlatformEvent sampleEvent(String eventId) {
        return new OrderDataPlatformEvent(eventId, 1L, 1L, 10_000L, "COMPLETED",
                List.of(new OrderDataPlatformEvent.OrderItemData(100L, "상품", 1, 10_000L, 10_000L)),
                LocalDateTime.now());
    }
}
