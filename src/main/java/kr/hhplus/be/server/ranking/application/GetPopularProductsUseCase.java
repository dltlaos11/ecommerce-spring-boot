package kr.hhplus.be.server.ranking.application;

import java.util.List;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.ranking.dto.PopularProductResponse;
import kr.hhplus.be.server.ranking.service.PopularProductService;
import lombok.RequiredArgsConstructor;

/**
 * 기간별 인기 상품 조회 (DB 주문 기록 집계)
 *
 * 집계 쿼리 한 번이라 트랜잭션을 두지 않는다(저장소 호출이 자체적으로 짧게 실행).
 */
@UseCase
@RequiredArgsConstructor
public class GetPopularProductsUseCase {

    private final PopularProductService popularProductService;

    public List<PopularProductResponse> execute(int limit, int days) {
        return popularProductService.getPopularProducts(limit, days);
    }
}
