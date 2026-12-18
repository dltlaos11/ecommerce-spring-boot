package kr.hhplus.be.server.ranking.service;

import kr.hhplus.be.server.order.event.OrderCompletedEvent;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.product.service.ProductService;
import kr.hhplus.be.server.ranking.dto.ProductRankingResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * ProductRankingService 단위 테스트
 */
@ExtendWith(MockitoExtension.class)
class ProductRankingServiceTest {

    @Mock
    private RedisTemplate<String, Object> redisTemplate;

    @Mock
    private ProductService productService;

    @Mock
    private ZSetOperations<String, Object> zSetOperations;

    private ProductRankingService rankingService;

    // 서비스 시간대(KST) 기준 2026-12-15 10:00. 테스트 JVM은 UTC다 (build.gradle.kts의 user.timezone)
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T01:00:00Z"), KST);

    @BeforeEach
    void setUp() {
        rankingService = new ProductRankingService(redisTemplate, productService, CLOCK);
    }

    @Test
    @DisplayName("일간 키 날짜는 KST 기준이다: 23:59:59는 그날, 00:00:01은 다음 날 (테스트 JVM이 UTC여도)")
    void 일간_키_날짜는_KST_자정에_바뀐다() {
        assertThat(ZoneId.systemDefault().getId()).isEqualTo("UTC"); // JVM 기본 시간대와 무관함을 보이기 위한 전제
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        OrderCompletedEvent event = new OrderCompletedEvent(1L, 100L, 1001L, "상품", 1, LocalDateTime.now());

        // 2026-12-15 23:59:59 KST = 2026-12-15 14:59:59 UTC
        new ProductRankingService(redisTemplate, productService,
                Clock.fixed(Instant.parse("2026-12-15T14:59:59Z"), KST)).handleOrderCompleted(event);
        // 2026-12-16 00:00:01 KST = 2026-12-15 15:00:01 UTC (UTC 날짜는 아직 15일)
        new ProductRankingService(redisTemplate, productService,
                Clock.fixed(Instant.parse("2026-12-15T15:00:01Z"), KST)).handleOrderCompleted(event);

        verify(zSetOperations).incrementScore("ranking:{product}:daily:2026-12-15", "1001", 1.0);
        verify(zSetOperations).incrementScore("ranking:{product}:daily:2026-12-16", "1001", 1.0);
    }

    @Test
    @DisplayName("주문 완료 이벤트 처리 시 랭킹 메트릭이 수집된다")
    void handleOrderCompleted_ShouldUpdateRanking() {
        // Given
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        
        OrderCompletedEvent event = new OrderCompletedEvent(
                1L, 100L, 1001L, "테스트 상품", 3, LocalDateTime.now()
        );
        
        String expectedKey = "ranking:{product}:daily:" + LocalDate.now(CLOCK);

        // When
        rankingService.handleOrderCompleted(event);

        // Then
        verify(zSetOperations).incrementScore(expectedKey, "1001", 3.0);
        verify(redisTemplate).expire(eq(expectedKey), any());
    }

    @Test
    @DisplayName("일간 TOP 랭킹 조회 시 상품 정보와 함께 반환된다")
    void getDailyTopProducts_ShouldReturnRankingWithProductInfo() {
        // Given
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        
        int limit = 5;
        String dailyKey = "ranking:{product}:daily:" + LocalDate.now(CLOCK);
        
        // Redis에서 반환될 랭킹 데이터 Mock
        ZSetOperations.TypedTuple<Object> tuple1 = 
                ZSetOperations.TypedTuple.of("1001", 10.0);
        ZSetOperations.TypedTuple<Object> tuple2 = 
                ZSetOperations.TypedTuple.of("1002", 8.0);
        
        // Set.of는 순회 순서가 JVM마다 랜덤 → 실제 Redis처럼 랭킹 순서를 보존해야 함
        Set<ZSetOperations.TypedTuple<Object>> mockRankings = new java.util.LinkedHashSet<>(
                java.util.List.of(tuple1, tuple2));
        
        when(zSetOperations.reverseRangeWithScores(dailyKey, 0, limit - 1))
                .thenReturn(mockRankings);

        // ProductService에서 반환될 상품 정보 Mock
        List<ProductResponse> mockProducts = List.of(
                new ProductResponse(1001L, "상품1", new BigDecimal("10000"), 100, LocalDateTime.now()),
                new ProductResponse(1002L, "상품2", new BigDecimal("20000"), 50, LocalDateTime.now())
        );
        
        when(productService.getProductsByIds(List.of(1001L, 1002L)))
                .thenReturn(mockProducts);

        // When
        List<ProductRankingResponse> result = rankingService.getDailyTopProducts(limit);

        // Then
        assertThat(result).hasSize(2);
        
        ProductRankingResponse first = result.get(0);
        assertThat(first.rank()).isEqualTo(1);
        assertThat(first.productId()).isEqualTo(1001L);
        assertThat(first.productName()).isEqualTo("상품1");
        assertThat(first.orderCount()).isEqualTo(10L);
        assertThat(first.score()).isEqualTo(10.0);

        ProductRankingResponse second = result.get(1);
        assertThat(second.rank()).isEqualTo(2);
        assertThat(second.productId()).isEqualTo(1002L);
        assertThat(second.productName()).isEqualTo("상품2");
        assertThat(second.orderCount()).isEqualTo(8L);
        assertThat(second.score()).isEqualTo(8.0);
    }

    @Test
    @DisplayName("3일 집계 랭킹 조회 시 ZUNIONSTORE가 실행된다")
    void getWeeklyTopProducts_ShouldUseZUnionStore() {
        // Given
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        
        int limit = 3;
        LocalDate today = LocalDate.now(CLOCK);
        String weeklyKey = "ranking:{product}:3days:" + today;
        String day1Key = "ranking:{product}:daily:" + today;
        String day2Key = "ranking:{product}:daily:" + today.minusDays(1);
        String day3Key = "ranking:{product}:daily:" + today.minusDays(2);

        // ZUNIONSTORE 결과 Mock
        ZSetOperations.TypedTuple<Object> tuple = 
                ZSetOperations.TypedTuple.of("1001", 15.0);
        Set<ZSetOperations.TypedTuple<Object>> mockResult = Set.of(tuple);
        
        when(zSetOperations.reverseRangeWithScores(weeklyKey, 0, limit - 1))
                .thenReturn(mockResult);

        // 상품 정보 Mock
        List<ProductResponse> mockProducts = List.of(
                new ProductResponse(1001L, "상품1", new BigDecimal("10000"), 100, LocalDateTime.now())
        );
        when(productService.getProductsByIds(List.of(1001L)))
                .thenReturn(mockProducts);

        // When
        List<ProductRankingResponse> result = rankingService.getWeeklyTopProducts(limit);

        // Then
        verify(zSetOperations).unionAndStore(eq(day1Key), eq(List.of(day2Key, day3Key)), eq(weeklyKey));
        verify(redisTemplate).expire(eq(weeklyKey), any());
        
        assertThat(result).hasSize(1);
        assertThat(result.get(0).productId()).isEqualTo(1001L);
        assertThat(result.get(0).score()).isEqualTo(15.0);
    }

    @Test
    @DisplayName("특정 상품의 랭킹 조회가 정상 동작한다")
    void getProductRank_ShouldReturnCorrectRank() {
        // Given
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        
        Long productId = 1001L;
        String dailyKey = "ranking:{product}:daily:" + LocalDate.now(CLOCK);
        
        when(zSetOperations.score(dailyKey, productId.toString())).thenReturn(5.0);
        when(zSetOperations.count(dailyKey, Math.nextUp(5.0), Double.POSITIVE_INFINITY)).thenReturn(2L); // 나보다 많이 팔린 상품 2개

        // When
        Long rank = rankingService.getProductRank(productId);

        // Then
        assertThat(rank).isEqualTo(3L);
    }

    @Test
    @DisplayName("동점이면 상품 ID 숫자 순으로 정렬하고 같은 순위를 주며, 정확히 N개로 자른다 (Redis 기본 순서는 문자열 비교)")
    void 동점은_상품_ID_숫자_순_같은_순위_N개() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        String dailyKey = "ranking:{product}:daily:" + LocalDate.now(CLOCK);
        // 실제 Redis 순서: 동점(4점)은 멤버 문자열의 역순 → "9" > "2" > "10". 상위 3개 요청 시 1, 9, 2가 온다
        when(zSetOperations.reverseRangeWithScores(dailyKey, 0, 2)).thenReturn(new java.util.LinkedHashSet<>(List.of(
                ZSetOperations.TypedTuple.of("1", 9.0), ZSetOperations.TypedTuple.of("9", 4.0),
                ZSetOperations.TypedTuple.of("2", 4.0))));
        // 3번째 점수(4점) 이상을 모두 다시 받는다: 동점인 "10"이 경계 밖에 있었다
        when(zSetOperations.reverseRangeByScoreWithScores(dailyKey, 4.0, Double.POSITIVE_INFINITY))
                .thenReturn(new java.util.LinkedHashSet<>(List.of(
                        ZSetOperations.TypedTuple.of("1", 9.0), ZSetOperations.TypedTuple.of("9", 4.0),
                        ZSetOperations.TypedTuple.of("2", 4.0), ZSetOperations.TypedTuple.of("10", 4.0))));
        when(productService.getProductsByIds(List.of(1L, 2L, 9L))).thenReturn(List.of(
                new ProductResponse(1L, "상품1", BigDecimal.ONE, 1, LocalDateTime.now()),
                new ProductResponse(2L, "상품2", BigDecimal.ONE, 1, LocalDateTime.now()),
                new ProductResponse(9L, "상품9", BigDecimal.ONE, 1, LocalDateTime.now())));

        List<ProductRankingResponse> top3 = rankingService.getDailyTopProducts(3);

        // 숫자 순서: 2 < 9 < 10 → 10은 잘린다. 동점은 같은 순위 (1, 2, 2)
        assertThat(top3).extracting(ProductRankingResponse::productId).containsExactly(1L, 2L, 9L);
        assertThat(top3).extracting(ProductRankingResponse::rank).containsExactly(1, 2, 2);
    }

    @Test
    @DisplayName("특정 상품 순위도 동점이면 같다 (나보다 많이 팔린 상품 수 + 1)")
    void 특정_상품_순위의_동점() {
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        String dailyKey = "ranking:{product}:daily:" + LocalDate.now(CLOCK);
        when(zSetOperations.score(dailyKey, "9")).thenReturn(4.0);
        when(zSetOperations.score(dailyKey, "10")).thenReturn(4.0);
        when(zSetOperations.count(dailyKey, Math.nextUp(4.0), Double.POSITIVE_INFINITY)).thenReturn(1L);

        // 과거 ZREVRANK였다면 "9"는 2위, "10"은 4위처럼 문자열 순서로 갈렸다
        assertThat(rankingService.getProductRank(9L)).isEqualTo(2L);
        assertThat(rankingService.getProductRank(10L)).isEqualTo(2L);
    }

    @Test
    @DisplayName("랭킹 데이터 초기화가 정상 동작한다")
    void clearRankingData_ShouldDeleteRedisKey() {
        // Given
        LocalDate date = LocalDate.of(2024, 1, 1);
        String expectedKey = "ranking:{product}:daily:" + date;

        // When
        rankingService.clearRankingData(date);

        // Then
        verify(redisTemplate).delete(expectedKey);
    }

    @Test
    @DisplayName("랭킹 데이터가 없는 경우 빈 리스트를 반환한다")
    void getDailyTopProducts_WhenNoData_ShouldReturnEmptyList() {
        // Given
        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        
        int limit = 10;
        String dailyKey = "ranking:{product}:daily:" + LocalDate.now(CLOCK);
        
        when(zSetOperations.reverseRangeWithScores(dailyKey, 0, limit - 1))
                .thenReturn(Set.of());

        // When
        List<ProductRankingResponse> result = rankingService.getDailyTopProducts(limit);

        // Then
        assertThat(result).isEmpty();
        verify(productService, never()).getProductsByIds(any());
    }
}