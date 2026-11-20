package kr.hhplus.be.server.coupon.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.ZSetOperations;

import com.fasterxml.jackson.databind.ObjectMapper;

import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueRequest;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.exception.CouponAlreadyIssuedException;
import kr.hhplus.be.server.coupon.exception.CouponExhaustedException;
import kr.hhplus.be.server.coupon.repository.CouponRepository;

/**
 * RedisCouponService 단위 테스트
 */
@ExtendWith(MockitoExtension.class)
class RedisCouponServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private CouponRepository couponRepository;

    @Mock
    private ObjectMapper objectMapper;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private SetOperations<String, String> setOperations;

    @Mock
    private ZSetOperations<String, String> zSetOperations;

    @Mock
    private kr.hhplus.be.server.common.event.EventPublisher eventPublisher;

    @InjectMocks
    private RedisCouponService redisCouponService;

    @Test
    @DisplayName("비동기 쿠폰 발급 요청이 성공적으로 처리된다")
    void requestCouponIssueAsync_ShouldSuccess() throws Exception {
        // Given
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        // opsForZSet 스터빙 제거: Kafka 전환 후 발급 요청 경로는 ZSet 대기열을 쓰지 않음

        Long userId = 1L;
        Long couponId = 100L;
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, couponId);

        // Redis 검증 Mock
        when(setOperations.isMember(anyString(), anyString())).thenReturn(false); // 중복 발급 아님
        when(valueOperations.get(anyString())).thenReturn("10"); // 재고 10개
        when(setOperations.add(anyString(), anyString())).thenReturn(1L); // 발급 자격 선점 성공
        when(valueOperations.decrement(anyString())).thenReturn(9L); // 재고 차감 성공

        // ObjectMapper Mock
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");

        // When
        AsyncCouponIssueResponse response = redisCouponService.requestCouponIssueAsync(request);

        // Then
        assertThat(response).isNotNull();
        assertThat(response.status()).isEqualTo("PENDING");
        assertThat(response.requestId()).isNotNull();
        assertThat(response.message()).contains("대기열에 추가");

        // Redis 연산 검증
        verify(setOperations).isMember(contains("coupon:issued:"), eq("1"));
        verify(valueOperations).decrement(contains("coupon:stock:"));
        verify(setOperations).add(contains("coupon:issued:"), eq("1"));
        // Kafka 전환 후: ZSet 대기열 직접 추가 대신 쿠폰 발급 이벤트를 발행한다
        verify(eventPublisher).publishEvent(any(kr.hhplus.be.server.common.event.DomainEvent.class));
    }

    @Test
    @DisplayName("중복 발급 시 예외가 발생한다")
    void requestCouponIssueAsync_ShouldThrowException_WhenAlreadyIssued() {
        // Given
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations); // saveRequestStatus에서 필요

        Long userId = 1L;
        Long couponId = 100L;
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, couponId);

        when(setOperations.isMember(anyString(), anyString())).thenReturn(true); // 이미 발급됨

        // When & Then
        assertThatThrownBy(() -> redisCouponService.requestCouponIssueAsync(request))
                .isInstanceOf(CouponAlreadyIssuedException.class);

        // 이후 처리가 진행되지 않았는지 확인
        verify(valueOperations, never()).decrement(anyString());
        verify(zSetOperations, never()).add(anyString(), anyString(), anyDouble());
        // 회귀 방지: 과거에는 롤백이 기존 사용자의 발급 기록을 SREM하고 재고를 INCR했다
        verify(setOperations, never()).remove(anyString(), any());
        verify(valueOperations, never()).increment(anyString());
    }

    @Test
    @DisplayName("재고 부족 시 예외가 발생한다")
    void requestCouponIssueAsync_ShouldThrowException_WhenStockExhausted() {
        // Given
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        Long userId = 1L;
        Long couponId = 100L;
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, couponId);

        when(setOperations.isMember(anyString(), anyString())).thenReturn(false);
        when(valueOperations.get(anyString())).thenReturn("0"); // 재고 0개

        // When & Then
        assertThatThrownBy(() -> redisCouponService.requestCouponIssueAsync(request))
                .isInstanceOf(CouponExhaustedException.class);

        verify(valueOperations, never()).decrement(anyString());
        // 회귀 방지: 아무것도 바꾸지 않은 요청이 재고를 늘리면 안 된다
        verify(valueOperations, never()).increment(anyString());
        verify(setOperations, never()).add(anyString(), anyString());
    }

    @Test
    @DisplayName("재고 차감 실패 시 예외가 발생한다")
    void requestCouponIssueAsync_ShouldThrowException_WhenDecrementFails() {
        // Given
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        Long userId = 1L;
        Long couponId = 100L;
        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(userId, couponId);

        when(setOperations.isMember(anyString(), anyString())).thenReturn(false);
        when(valueOperations.get(anyString())).thenReturn("5");
        when(setOperations.add(anyString(), anyString())).thenReturn(1L);
        when(valueOperations.decrement(anyString())).thenReturn(-1L); // 재고 차감 후 음수

        // When & Then
        assertThatThrownBy(() -> redisCouponService.requestCouponIssueAsync(request))
                .isInstanceOf(CouponExhaustedException.class);

        // 차감 보상(decrementStock)만 1번. 과거에는 롤백에서 한 번 더 INCR해 실패할 때마다 재고가 늘었다
        verify(valueOperations, times(1)).increment(contains("coupon:stock:"));
        // 이 요청이 선점한 발급 기록은 되돌린다
        verify(setOperations).remove(contains("coupon:issued:"), eq("1"));
    }

    @Test
    @DisplayName("같은 사용자의 동시 요청은 SADD 선점에서 한 건만 통과한다")
    void requestCouponIssueAsync_ShouldRejectConcurrentDuplicate_WhenClaimFails() {
        // Given: isMember 확인은 둘 다 통과했지만, 다른 요청이 먼저 SADD한 상황
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(1L, 100L);

        when(setOperations.isMember(anyString(), anyString())).thenReturn(false);
        when(valueOperations.get(anyString())).thenReturn("5");
        when(setOperations.add(anyString(), anyString())).thenReturn(0L); // 이미 존재

        // When & Then
        assertThatThrownBy(() -> redisCouponService.requestCouponIssueAsync(request))
                .isInstanceOf(CouponAlreadyIssuedException.class);

        verify(valueOperations, never()).decrement(anyString());
        verify(valueOperations, never()).increment(anyString());
        verify(setOperations, never()).remove(anyString(), any()); // 먼저 선점한 요청의 기록 보존
    }

    @Test
    @DisplayName("요청 상태 PENDING은 Kafka 발행보다 먼저 저장한다 (컨슈머의 COMPLETED를 덮어쓰지 않도록)")
    void requestCouponIssueAsync_ShouldSavePendingBeforePublishing() throws Exception {
        // Given
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        when(setOperations.isMember(anyString(), anyString())).thenReturn(false);
        when(valueOperations.get(anyString())).thenReturn("5");
        when(setOperations.add(anyString(), anyString())).thenReturn(1L);
        when(valueOperations.decrement(anyString())).thenReturn(4L);
        when(objectMapper.writeValueAsString(any())).thenReturn("{}");

        // When
        redisCouponService.requestCouponIssueAsync(new AsyncCouponIssueRequest(1L, 100L));

        // Then: 상태 저장 → 발행 순서. 반대면 빠른 컨슈머의 COMPLETED를 PENDING이 덮어쓴다
        var inOrder = inOrder(valueOperations, eventPublisher);
        inOrder.verify(valueOperations).set(startsWith("coupon:request:"), anyString(), any(java.time.Duration.class));
        inOrder.verify(eventPublisher).publishEvent(any());
    }

    @Test
    @DisplayName("Kafka 발행 실패 시 차감한 재고와 선점한 발급 기록을 모두 되돌린다")
    void requestCouponIssueAsync_ShouldRollbackAll_WhenPublishFails() {
        // Given
        when(redisTemplate.opsForSet()).thenReturn(setOperations);
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        AsyncCouponIssueRequest request = new AsyncCouponIssueRequest(1L, 100L);

        when(setOperations.isMember(anyString(), anyString())).thenReturn(false);
        when(valueOperations.get(anyString())).thenReturn("5");
        when(setOperations.add(anyString(), anyString())).thenReturn(1L);
        when(valueOperations.decrement(anyString())).thenReturn(4L);
        doThrow(new RuntimeException("Kafka 장애")).when(eventPublisher).publishEvent(any());

        // When & Then
        assertThatThrownBy(() -> redisCouponService.requestCouponIssueAsync(request))
                .isInstanceOf(RuntimeException.class);

        verify(valueOperations, times(1)).increment(contains("coupon:stock:"));
        verify(setOperations).remove(contains("coupon:issued:"), eq("1"));
    }

    @Test
    @DisplayName("요청 상태 조회가 정상 동작한다")
    void getRequestStatus_ShouldReturnCorrectStatus() throws Exception {
        // Given
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        String requestId = "test-request-id";
        String statusJson = "{\"requestId\":\"test-request-id\",\"status\":\"COMPLETED\"}";
        AsyncCouponIssueResponse expectedResponse = new AsyncCouponIssueResponse(
                requestId, "COMPLETED", "완료", null, null, null);

        when(valueOperations.get("coupon:request:" + requestId)).thenReturn(statusJson);
        when(objectMapper.readValue(statusJson, AsyncCouponIssueResponse.class))
                .thenReturn(expectedResponse);

        // When
        AsyncCouponIssueResponse response = redisCouponService.getRequestStatus(requestId);

        // Then
        assertThat(response).isEqualTo(expectedResponse);
        verify(valueOperations).get("coupon:request:" + requestId);
        verify(objectMapper).readValue(statusJson, AsyncCouponIssueResponse.class);
    }

    @Test
    @DisplayName("존재하지 않는 요청 ID 조회 시 예외가 발생한다")
    void getRequestStatus_ShouldThrowException_WhenRequestNotFound() {
        // Given
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        String requestId = "non-existent-request";
        when(valueOperations.get("coupon:request:" + requestId)).thenReturn(null);

        // When & Then
        assertThatThrownBy(() -> redisCouponService.getRequestStatus(requestId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("존재하지 않는 요청 ID");
    }

    @Test
    @DisplayName("쿠폰 재고 적재 - 재고 키가 없으면 DB 잔여 수량으로 적재한다")
    void initializeCouponStock_ShouldInitializeCorrectly() {
        // Given
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        Long couponId = 100L;
        Coupon mockCoupon = createMockCoupon(couponId, 50); // 남은 재고 50개 (중첩 스터빙을 피하려 먼저 생성)
        when(couponRepository.findById(couponId)).thenReturn(Optional.of(mockCoupon));
        when(valueOperations.setIfAbsent(eq("coupon:stock:" + couponId), eq("50"), any())).thenReturn(true);

        // When
        boolean loaded = redisCouponService.initializeCouponStock(couponId);

        // Then
        assertThat(loaded).isTrue();
        verify(valueOperations, never()).set(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("쿠폰 재고 적재 - 이미 운영 중인 재고 키는 덮어쓰지 않는다")
    void initializeCouponStock_ShouldNotOverwriteLiveCounter() {
        // Given: 이미 20장 나가 Redis 재고는 30인데, DB 잔여 수량은 컨슈머 처리 전이라 50으로 보임
        // 과거에는 SET으로 덮어써 재고가 50으로 늘어났다
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);
        Long couponId = 100L;
        Coupon mockCoupon = createMockCoupon(couponId, 50); // 남은 재고 50개 (중첩 스터빙을 피하려 먼저 생성)
        when(couponRepository.findById(couponId)).thenReturn(Optional.of(mockCoupon));
        when(valueOperations.setIfAbsent(eq("coupon:stock:" + couponId), eq("50"), any())).thenReturn(false);

        // When
        boolean loaded = redisCouponService.initializeCouponStock(couponId);

        // Then
        assertThat(loaded).isFalse();
        verify(valueOperations, never()).set(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("큐 크기 조회가 정상 동작한다")
    void getQueueSize_ShouldReturnCorrectSize() {
        // Given
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);

        Long expectedSize = 5L;
        when(zSetOperations.zCard("coupon:queue:processing")).thenReturn(expectedSize);

        // When
        Long queueSize = redisCouponService.getQueueSize();

        // Then
        assertThat(queueSize).isEqualTo(expectedSize);
        verify(zSetOperations).zCard("coupon:queue:processing");
    }

    @Test
    @DisplayName("현재 재고 조회가 정상 동작한다")
    void getCurrentStock_ShouldReturnCorrectStock() {
        // Given
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        Long couponId = 100L;
        String expectedStock = "25";
        when(valueOperations.get("coupon:stock:" + couponId)).thenReturn(expectedStock);

        // When
        Integer currentStock = redisCouponService.getCurrentStock(couponId);

        // Then
        assertThat(currentStock).isEqualTo(25);
        verify(valueOperations).get("coupon:stock:" + couponId);
    }

    @Test
    @DisplayName("재고 정보가 없는 경우 null을 반환한다")
    void getCurrentStock_ShouldReturnNull_WhenStockNotFound() {
        // Given
        when(redisTemplate.opsForValue()).thenReturn(valueOperations);

        Long couponId = 100L;
        when(valueOperations.get("coupon:stock:" + couponId)).thenReturn(null);

        // When
        Integer currentStock = redisCouponService.getCurrentStock(couponId);

        // Then
        assertThat(currentStock).isNull();
    }

    private Coupon createMockCoupon(Long couponId, Integer remainingQuantity) {
        Coupon coupon = mock(Coupon.class);
        when(coupon.getRemainingQuantity()).thenReturn(remainingQuantity);
        return coupon;
    }
}