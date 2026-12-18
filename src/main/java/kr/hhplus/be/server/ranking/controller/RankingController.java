package kr.hhplus.be.server.ranking.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.ranking.dto.ProductRankingResponse;
import kr.hhplus.be.server.ranking.application.ClearRankingUseCase;
import kr.hhplus.be.server.ranking.application.GetProductRankingUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * 상품 랭킹 API 컨트롤러
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/ranking")
@RequiredArgsConstructor
@Tag(name = "상품 랭킹", description = "Redis Sorted Set 기반 실시간 인기 상품 랭킹 API. 주문 완료 시 커밋 후(AFTER_COMMIT) 판매 수량이 집계됩니다")
public class RankingController {

    private final GetProductRankingUseCase getProductRankingUseCase;
    private final ClearRankingUseCase clearRankingUseCase;

    /**
     * 일간 인기 상품 TOP 랭킹 조회
     * 
     * @param limit 조회할 상품 수 (기본값: 10)
     */
    @GetMapping("/products/daily")
    @Operation(summary = "일간 인기 상품 TOP 조회", description = """
            오늘 판매 수량 기준 상위 상품을 반환합니다.

            데이터 출처: Redis Sorted Set `ranking:{product}:daily:{yyyy-MM-dd}` (점수 = 누적 판매 수량)
            집계 시점: 주문 트랜잭션 **커밋 후**. 주문이 실패하면 집계되지 않습니다.
            """)
    public CommonResponse<List<ProductRankingResponse>> getDailyTopProducts(
            @Parameter(description = "조회할 상품 수", example = "10") @RequestParam(defaultValue = "10") int limit) {
        
        log.info("📊 일간 TOP 랭킹 조회 요청: limit={}", limit);
        
        List<ProductRankingResponse> rankings = getProductRankingUseCase.executeGetDaily(limit);
        
        log.info("✅ 일간 TOP 랭킹 조회 완료: 조회된 상품 수={}", rankings.size());
        
        return CommonResponse.success(rankings);
    }

    /**
     * 3일 집계 인기 상품 TOP 랭킹 조회
     *
     * @param limit 조회할 상품 수 (기본값: 5, 요구사항 "최근 3일 상위 5개")
     */
    @GetMapping("/products/weekly")
    @Operation(summary = "3일 집계 인기 상품 TOP 조회", description = """
            오늘·어제·그저께 3일치 판매 수량을 합산한 상위 상품을 반환합니다. 기본값은 요구사항대로 **상위 5개**입니다.
            (경로가 weekly이지만 실제 집계 기간은 **3일**입니다)
            같은 기준을 주문 기록(DB)으로 집계하는 API는 `GET /api/v1/products/popular`입니다.
            날짜는 KST 기준이고, 동점은 같은 순위이며 같은 순위 안에서는 상품 ID 순입니다(정확히 N개로 자름).

            동작: 일간 키 3개를 `ZUNIONSTORE`로 합산해 `ranking:{product}:3days:{today}`에 저장 후 조회
            """)
    public CommonResponse<List<ProductRankingResponse>> getWeeklyTopProducts(
            @Parameter(description = "조회할 상품 수", example = "5") @RequestParam(defaultValue = "5") int limit) {
        
        log.info("📊 3일 집계 TOP 랭킹 조회 요청: limit={}", limit);
        
        List<ProductRankingResponse> rankings = getProductRankingUseCase.executeGetThreeDays(limit);
        
        log.info("✅ 3일 집계 TOP 랭킹 조회 완료: 조회된 상품 수={}", rankings.size());
        
        return CommonResponse.success(rankings);
    }

    /**
     * 특정 상품의 현재 랭킹 조회
     * 
     * @param productId 상품 ID
     */
    @GetMapping("/products/{productId}/rank")
    @Operation(summary = "특정 상품의 일간 순위 조회", description = """
            해당 상품의 오늘 순위를 **1부터 시작하는 등수**로 반환합니다.

            판매 이력이 없어 랭킹에 없는 상품이면 `data: null`을 반환합니다.
            """)
    public CommonResponse<Long> getProductRank(
            @Parameter(description = "상품 ID", example = "1", required = true) @PathVariable Long productId) {
        
        log.info("📊 상품 랭킹 조회 요청: productId={}", productId);
        
        Long rank = getProductRankingUseCase.executeGetRank(productId);
        
        if (rank != null) {
            log.info("✅ 상품 랭킹 조회 완료: productId={}, rank={}", productId, rank);
        } else {
            log.info("📊 상품 랭킹 데이터 없음: productId={}", productId);
        }
        
        return CommonResponse.success(rank);
    }

    /**
     * 랭킹 데이터 초기화 (관리자 기능)
     * 
     * @param date 초기화할 날짜 (YYYY-MM-DD 형식)
     */
    @DeleteMapping("/admin/clear")
    @Operation(summary = "랭킹 데이터 초기화 (관리자)", description = """
            지정한 날짜의 일간 랭킹 키를 삭제합니다. 검증·테스트 후 정리용입니다.

            날짜 형식이 잘못되면 400을 반환합니다.
            """)
    public CommonResponse<Void> clearRankingData(
            @Parameter(description = "초기화할 날짜 (yyyy-MM-dd)", example = "2026-08-11", required = true) @RequestParam String date) {
        
        log.info("🗑️ 랭킹 데이터 초기화 요청: date={}", date);
        
        try {
            LocalDate targetDate = LocalDate.parse(date);
            clearRankingUseCase.execute(targetDate);
            
            log.info("✅ 랭킹 데이터 초기화 완료: date={}", date);
            
            return CommonResponse.success(null);
            
        } catch (Exception e) {
            log.error("❌ 랭킹 데이터 초기화 실패: date={}", date, e);
            throw new IllegalArgumentException("잘못된 날짜 형식입니다: " + date);
        }
    }
}