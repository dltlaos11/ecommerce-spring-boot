package kr.hhplus.be.server.external;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

import kr.hhplus.be.server.external.dataplatform.DataPlatformClient;
import kr.hhplus.be.server.external.dataplatform.DataPlatformResponse;
import kr.hhplus.be.server.order.event.OrderDataPlatformEvent;

@ExtendWith(MockitoExtension.class)
@DisplayName("데이터 플랫폼 컨슈머: 멱등성과 실패 처리")
class DataPlatformConsumerTest {

    @Mock
    private DataPlatformClient dataPlatformClient;
    @Mock
    private StringRedisTemplate redisTemplate;
    @Mock
    private ValueOperations<String, String> valueOperations;

    @InjectMocks
    private DataPlatformConsumer consumer;

    private OrderDataPlatformEvent event;
    private String sentKey;

    @BeforeEach
    void setUp() {
        event = new OrderDataPlatformEvent("event-1", 10L, 1L, 30_000L, "COMPLETED",
                List.of(new OrderDataPlatformEvent.OrderItemData(100L, "상품", 3, 10_000L, 30_000L)),
                LocalDateTime.now());
        sentKey = DataPlatformConsumer.SENT_KEY_PREFIX + "event-1";
    }

    @Test
    @DisplayName("처음 온 이벤트는 전송하고 전송 기록을 남긴다")
    void 처음_온_이벤트는_전송하고_기록한다() {
        when(redisTemplate.hasKey(sentKey)).thenReturn(false);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(dataPlatformClient.sendEventData(event)).thenReturn(DataPlatformResponse.success("m-1"));

        consumer.handleOrderCompleted(event, null, 0, 0L);

        verify(dataPlatformClient).sendEventData(event);
        verify(valueOperations).set(eq(sentKey), eq("1"), any(Duration.class));
    }

    @Test
    @DisplayName("이미 전송한 이벤트가 다시 오면 전송하지 않는다")
    void 재전달된_이벤트는_전송하지_않는다() {
        when(redisTemplate.hasKey(sentKey)).thenReturn(true);

        consumer.handleOrderCompleted(event, null, 0, 0L);

        verify(dataPlatformClient, never()).sendEventData(any());
    }

    @Test
    @DisplayName("전송에 실패하면 예외를 던져 재시도에 맡기고, 전송 기록을 남기지 않는다")
    void 전송_실패는_예외로_재시도하고_기록하지_않는다() {
        when(redisTemplate.hasKey(sentKey)).thenReturn(false);
        when(dataPlatformClient.sendEventData(event)).thenReturn(DataPlatformResponse.failure("장애"));

        assertThatThrownBy(() -> consumer.handleOrderCompleted(event, null, 0, 0L))
                .isInstanceOf(IllegalStateException.class);

        verify(redisTemplate, never()).opsForValue();
    }

    @Test
    @DisplayName("Redis 조회가 실패해도 전송한다 (유실보다 중복이 낫다)")
    void Redis_조회_실패해도_전송한다() {
        when(redisTemplate.hasKey(anyString())).thenThrow(new RuntimeException("Redis down"));
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(dataPlatformClient.sendEventData(event)).thenReturn(DataPlatformResponse.success("m-1"));

        consumer.handleOrderCompleted(event, null, 0, 0L);

        verify(dataPlatformClient).sendEventData(event);
    }
}
