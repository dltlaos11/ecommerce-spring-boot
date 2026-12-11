package kr.hhplus.be.server.ranking.application;

import java.util.List;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.ranking.dto.ProductRankingResponse;
import kr.hhplus.be.server.ranking.service.ProductRankingService;
import lombok.RequiredArgsConstructor;

/**
 * 실시간 상품 랭킹 조회 (Redis Sorted Set)
 *
 * 랭킹은 Redis에서 읽고, 상품 정보는 상품 서비스(캐시)로 채운다. DB 트랜잭션을 두지 않는다.
 */
@UseCase
@RequiredArgsConstructor
public class GetProductRankingUseCase {

    private final ProductRankingService rankingService;

    public List<ProductRankingResponse> executeGetDaily(int limit) {
        return rankingService.getDailyTopProducts(limit);
    }

    public List<ProductRankingResponse> executeGetThreeDays(int limit) {
        return rankingService.getWeeklyTopProducts(limit);
    }

    /**
     * @return 1부터 시작하는 오늘의 등수, 랭킹에 없으면 null
     */
    public Long executeGetRank(Long productId) {
        return rankingService.getProductRank(productId);
    }
}
