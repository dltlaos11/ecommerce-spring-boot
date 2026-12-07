package kr.hhplus.be.server.ranking.service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.stream.IntStream;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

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

    @Transactional(readOnly = true)
    public List<PopularProductResponse> getPopularProducts(int limit, int days) {
        List<ProductSalesSummary> summaries = orderItemRepository.findTopSellingSince(
                LocalDateTime.now().minusDays(days), limit);

        return IntStream.range(0, summaries.size())
                .mapToObj(i -> toResponse(i + 1, summaries.get(i)))
                .toList();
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
