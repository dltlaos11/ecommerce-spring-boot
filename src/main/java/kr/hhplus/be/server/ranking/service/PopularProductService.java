package kr.hhplus.be.server.ranking.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Service;

import kr.hhplus.be.server.order.repository.OrderItemRepository;
import kr.hhplus.be.server.order.repository.ProductSalesSummary;
import kr.hhplus.be.server.ranking.dto.PopularProductResponse;
import lombok.RequiredArgsConstructor;

/**
 * 기간별 인기 상품 (DB 집계)
 *
 * 과거에는 ProductService에 있었다. 주문 데이터를 읽느라 product → order 의존이 생겨,
 * 이미 있던 order → product(주문 시 상품 조회·재고 차감)와 순환을 이뤘다. 판매 집계는 랭킹의 일이라 여기로 옮겼다.
 *
 * Redis 랭킹(ProductRankingService)과의 차이: Redis는 주문 커밋 시 누적하는 실시간 수량 랭킹(일간·3일 고정),
 * 이 서비스는 임의 기간(days)의 수량·금액을 DB 주문 기록으로 집계한다.
 */
@Service
@RequiredArgsConstructor
public class PopularProductService {

    private final OrderItemRepository orderItemRepository;
    private final Clock clock;

    public List<PopularProductResponse> getPopularProducts(int limit, int days) {
        List<ProductSalesSummary> summaries = orderItemRepository.findTopSellingSince(since(days), limit);

        // 정렬(수량 내림차순, 같으면 상품 ID 오름차순)과 개수 자르기는 SQL이 한다. 순위만 동점이면 같게 매긴다
        // (Redis 랭킹과 같은 규칙: 1, 2, 2, 4)
        List<PopularProductResponse> responses = new ArrayList<>();
        int rank = 0;
        Long previousQuantity = null;
        for (int i = 0; i < summaries.size(); i++) {
            ProductSalesSummary summary = summaries.get(i);
            if (!summary.totalQuantity().equals(previousQuantity)) {
                rank = i + 1;
                previousQuantity = summary.totalQuantity();
            }
            responses.add(toResponse(rank, summary));
        }
        return responses;
    }

    /**
     * "최근 N일"의 시작 시각: 서비스 시간대(KST) 달력 기준으로 오늘을 포함한 N일 전 0시
     *
     * Redis 랭킹의 3일(오늘·어제·그저께 날짜 키)과 같은 기간이 되도록 한다. 과거에는 now().minusDays(N), 즉 지금부터
     * 72시간 전이라 오전 10시에 조회하면 그저께보다 하루 앞선 날 10시부터 포함해 두 API의 기간이 달랐다.
     * 앱은 created_at을 JVM 시간대의 LocalDateTime으로 다루고, JDBC 드라이버(serverTimezone=UTC)가 UTC로 바꿔 저장·조회한다.
     * 조회 조건으로 넘기는 시각도 같은 변환을 거치므로, KST 0시라는 순간을 JVM 시간대의 시각으로 넘기면 된다
     * (운영 서버가 UTC든 KST든 같은 범위. 실측: KST JVM에서 10:32 주문 → DB 01:32, 최근 1일에 KST 00:00:01 행 포함·전날 23:59:59 행 제외).
     */
    LocalDateTime since(int days) {
        return LocalDate.now(clock).minusDays(days - 1L)
                .atStartOfDay(clock.getZone())
                .withZoneSameInstant(ZoneId.systemDefault())
                .toLocalDateTime();
    }

    private PopularProductResponse toResponse(int rank, ProductSalesSummary summary) {
        return new PopularProductResponse(
                rank,
                summary.productId(),
                summary.productName(),
                summary.productPrice(),
                Math.toIntExact(summary.totalQuantity()),
                summary.totalAmount());
    }
}
