package kr.hhplus.be.server.ranking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.order.repository.OrderItemRepository;
import kr.hhplus.be.server.order.repository.ProductSalesSummary;
import kr.hhplus.be.server.ranking.dto.PopularProductResponse;

@DisplayName("인기 상품(DB 집계)의 기간 계산")
class PopularProductServiceTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Test
    @DisplayName("최근 3일 = KST 달력으로 오늘 포함 3일 전 0시부터 (Redis 3일 랭킹과 같은 기간, 테스트 JVM이 UTC여도)")
    void 최근_3일은_KST_그저께_0시부터() {
        assertThat(ZoneId.systemDefault().getId()).isEqualTo("UTC"); // created_at이 UTC 시각으로 저장되는 상황
        // 2026-12-15 10:00 KST
        PopularProductService service = new PopularProductService(mock(OrderItemRepository.class),
                Clock.fixed(Instant.parse("2026-12-15T01:00:00Z"), KST));

        // 2026-12-13 00:00 KST = 2026-12-12 15:00 UTC (created_at과 같은 기준의 시각으로 바꿔 비교)
        assertThat(service.since(3)).isEqualTo(LocalDateTime.of(2026, 12, 12, 15, 0));
        // 과거 계산(now - 72시간)이었다면 2026-12-12 01:00 UTC(= 12일 10:00 KST)부터라 하루 가까이 더 포함했다
    }

    @Test
    @DisplayName("KST 자정 직후에도 '오늘'은 KST 날짜다 (UTC 날짜는 아직 전날)")
    void KST_자정_직후의_오늘() {
        // 2026-12-16 00:00:01 KST = 2026-12-15 15:00:01 UTC
        PopularProductService service = new PopularProductService(mock(OrderItemRepository.class),
                Clock.fixed(Instant.parse("2026-12-15T15:00:01Z"), KST));

        // 최근 1일 = 2026-12-16 00:00 KST = 2026-12-15 15:00 UTC
        assertThat(service.since(1)).isEqualTo(LocalDateTime.of(2026, 12, 15, 15, 0));
    }

    @Test
    @DisplayName("동점은 같은 순위다 (정렬과 개수 자르기는 SQL: 수량 내림차순, 같으면 상품 ID 오름차순)")
    void 동점은_같은_순위() {
        OrderItemRepository repository = mock(OrderItemRepository.class);
        PopularProductService service = new PopularProductService(repository, Clock.fixed(Instant.parse("2026-12-15T01:00:00Z"), KST));
        when(repository.findTopSellingSince(service.since(3), 5)).thenReturn(List.of(
                summary(1L, 9), summary(2L, 4), summary(9L, 4), summary(10L, 1)));

        List<PopularProductResponse> result = service.getPopularProducts(5, 3);

        assertThat(result).extracting(PopularProductResponse::productId).containsExactly(1L, 2L, 9L, 10L);
        assertThat(result).extracting(PopularProductResponse::rank).containsExactly(1, 2, 2, 4);
    }

    private ProductSalesSummary summary(Long productId, long quantity) {
        return new ProductSalesSummary(productId, "상품" + productId, BigDecimal.ONE, quantity, BigDecimal.valueOf(quantity));
    }
}
