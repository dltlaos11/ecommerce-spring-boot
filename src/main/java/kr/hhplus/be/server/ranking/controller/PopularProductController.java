package kr.hhplus.be.server.ranking.controller;

import java.util.List;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.ranking.dto.PopularProductResponse;
import kr.hhplus.be.server.ranking.application.GetPopularProductsUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 기간별 인기 상품 API
 *
 * URL은 상품 API 아래(/api/v1/products/popular)에 그대로 두고, 코드는 랭킹 패키지에 둔다.
 * 진입점까지 옮겨야 순환이 끊긴다. 서비스만 옮기면 상품 UseCase → 랭킹 → 상품 서비스로 순환이 모양만 바뀐다.
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Tag(name = "상품 관리", description = "상품 조회 및 검색 API")
public class PopularProductController {

    private final GetPopularProductsUseCase getPopularProductsUseCase;

    @GetMapping("/popular")
    @Operation(summary = "인기 상품 조회", description = """
            기간 내 판매 수량 기준 상위 N개 상품을 주문 기록(DB)으로 집계합니다.

            실시간 랭킹은 `GET /api/v1/ranking/products/daily`(Redis Sorted Set)를 사용하세요.
            """)
    public CommonResponse<List<PopularProductResponse>> getPopularProducts(
            @Parameter(description = "조회할 상품 개수", example = "5") @RequestParam(defaultValue = "5") int limit,
            @Parameter(description = "조회 기간 (일)", example = "7") @RequestParam(defaultValue = "30") int days) {

        if (limit <= 0 || limit > 100) {
            throw new IllegalArgumentException("조회 개수는 1-100 사이여야 합니다.");
        }
        if (days <= 0 || days > 365) {
            throw new IllegalArgumentException("조회 기간은 1-365일 사이여야 합니다.");
        }

        log.info("인기 상품 조회 요청 - limit: {}, 기간: {}일", limit, days);
        return CommonResponse.success(getPopularProductsUseCase.execute(limit, days));
    }
}
