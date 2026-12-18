package kr.hhplus.be.server.coupon.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;

import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.common.swagger.ApiErrorCodes;
import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueRequest;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.dto.CouponStockResponse;
import kr.hhplus.be.server.coupon.application.GetAsyncCouponStatusUseCase;
import kr.hhplus.be.server.coupon.application.InitializeCouponStockUseCase;
import kr.hhplus.be.server.coupon.application.RequestAsyncCouponIssueUseCase;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import jakarta.validation.Valid;

/**
 * 비동기 쿠폰 발급 API 컨트롤러 (Redis + Kafka)
 */
@Slf4j
@RestController
@RequestMapping("/api/v1/coupons/async")
@RequiredArgsConstructor
@Tag(name = "쿠폰 발급 (비동기)", description = "Redis 원자연산으로 선착순을 즉시 판정하고, DB 반영은 Kafka로 위임하는 대용량 트래픽용 발급 API")
public class CouponIssueController {
    
    private final RequestAsyncCouponIssueUseCase requestAsyncCouponIssueUseCase;
    private final GetAsyncCouponStatusUseCase getAsyncCouponStatusUseCase;
    private final InitializeCouponStockUseCase initializeCouponStockUseCase;
    
    @PostMapping("/issue")
    @ResponseStatus(HttpStatus.ACCEPTED)
    @Operation(summary = "비동기 쿠폰 발급 요청", description = """
            선착순 판정을 Redis에서 즉시 끝내고 requestId를 반환합니다. (202 Accepted)

            응답 시점에는 DB 반영이 **아직 완료되지 않았습니다.**
            실제 발급 여부는 `GET /api/v1/coupons/async/status/{requestId}`로 확인하세요.

            처리 흐름: Redis 중복 확인(SISMEMBER) → 재고 차감(DECR) → 발급 기록(SADD)
            → Kafka `coupon-issue` 토픽 발행 → Consumer가 DB에 영속화

            사전 조건: `POST /api/v1/coupons/async/{couponId}/initialize-stock`으로 Redis에 재고가 적재되어 있어야 합니다.
            """)
    @ApiErrorCodes({ ErrorCode.COUPON_NOT_FOUND, ErrorCode.COUPON_ISSUE_TYPE_MISMATCH, ErrorCode.COUPON_ALREADY_ISSUED, ErrorCode.COUPON_EXHAUSTED, ErrorCode.EVENT_PUBLISH_FAILED, ErrorCode.SERVICE_UNAVAILABLE })
    public CommonResponse<AsyncCouponIssueResponse> issueCouponAsync(
            @Valid @RequestBody AsyncCouponIssueRequest request) {
        
        log.info("🎫 비동기 쿠폰 발급 API 호출: userId={}, couponId={}", 
                request.userId(), request.couponId());
        
        try {
            AsyncCouponIssueResponse response = requestAsyncCouponIssueUseCase.execute(request);
            
            log.info("✅ 비동기 쿠폰 발급 요청 접수: requestId={}", response.requestId());
            
            return CommonResponse.success(response);
            
        } catch (Exception e) {
            log.error("❌ 비동기 쿠폰 발급 요청 실패: userId={}, couponId={}, error={}", 
                    request.userId(), request.couponId(), e.getMessage());
            throw e;
        }
    }
    
    @GetMapping("/status/{requestId}")
    @Operation(summary = "발급 요청 상태 조회 (폴링)", description = """
            발급 요청 후 진행 상태를 확인합니다. Redis에 24시간 보관됩니다.

            - `PENDING`: 접수됨, DB 반영 대기 중
            - `COMPLETED`: DB 반영 완료. `issuedCouponId`와 `completedAt`이 채워집니다
            - `FAILED`: Consumer 처리 실패

            `requestedAt`과 `completedAt`의 차이가 요청부터 DB 반영까지 걸린 시간입니다.
            """)
    @ApiErrorCodes({ ErrorCode.COUPON_REQUEST_NOT_FOUND })
    public CommonResponse<AsyncCouponIssueResponse> getIssueStatus(
            @Parameter(description = "발급 요청 시 응답받은 requestId (UUID)", example = "3fc5e3b6-028a-40db-8422-83644c10baf7", required = true) @PathVariable String requestId) {
        
        log.debug("📊 쿠폰 발급 상태 조회: requestId={}", requestId);
        
        try {
            AsyncCouponIssueResponse response = getAsyncCouponStatusUseCase.executeGetRequestStatus(requestId);
            
            log.debug("✅ 상태 조회 완료: requestId={}, status={}", requestId, response.status());
            
            return CommonResponse.success(response);
            
        } catch (Exception e) {
            log.error("❌ 상태 조회 실패: requestId={}, error={}", requestId, e.getMessage());
            throw e;
        }
    }
    
    @PostMapping("/{couponId}/initialize-stock")
    @Operation(summary = "쿠폰 재고 Redis 적재 (관리자)", description = """
            DB의 쿠폰 잔여 수량을 읽어 Redis에 `coupon:stock:{couponId}` 키로 적재합니다. (TTL 30일)

            비동기 발급은 이 Redis 키를 기준으로 선착순을 판정하므로,
            **비동기 발급 전에 반드시 한 번 호출해야 합니다.**

            이미 재고 키가 있으면 **덮어쓰지 않고 그대로 둡니다.** 처리 중인 발급 요청이 있으면
            DB 잔여 수량이 실제보다 많아서, 덮어쓰면 재고가 늘어나 초과 발급이 생기기 때문입니다.
            """)
    @ApiErrorCodes({ ErrorCode.COUPON_NOT_FOUND, ErrorCode.COUPON_ISSUE_TYPE_MISMATCH })
    public CommonResponse<String> initializeCouponStock(
            @Parameter(description = "쿠폰 ID", example = "1", required = true) @PathVariable Long couponId) {
        
        log.info("🔄 쿠폰 재고 초기화 요청: couponId={}", couponId);
        
        try {
            boolean loaded = initializeCouponStockUseCase.execute(couponId);

            log.info("✅ 쿠폰 재고 초기화 요청 처리: couponId={}, loaded={}", couponId, loaded);

            return CommonResponse.success(loaded
                    ? "쿠폰 재고가 성공적으로 초기화되었습니다."
                    : "이미 적재된 재고가 있어 유지했습니다. (운영 중인 재고는 덮어쓰지 않습니다)");
            
        } catch (Exception e) {
            log.error("❌ 쿠폰 재고 초기화 실패: couponId={}, error={}", couponId, e.getMessage());
            throw e;
        }
    }
    
    
    @GetMapping("/{couponId}/stock")
    @Operation(summary = "Redis 쿠폰 재고 조회", description = """
            Redis에 적재된 현재 잔여 재고를 반환합니다. (DB 값이 아닌 Redis 실시간 값)

            재고가 적재되지 않은 쿠폰이면 자동으로 초기화를 시도합니다.
            """)
    public CommonResponse<CouponStockResponse> getCouponStock(
            @Parameter(description = "쿠폰 ID", example = "1", required = true) @PathVariable Long couponId) {
        
        try {
            Integer currentStock = getAsyncCouponStatusUseCase.executeGetStock(couponId);
            CouponStockResponse stockInfo = CouponStockResponse.of(couponId, currentStock);
            
            log.debug("📊 쿠폰 재고 조회: couponId={}, stock={}", couponId, currentStock);
            
            return CommonResponse.success(stockInfo);
            
        } catch (Exception e) {
            log.error("❌ 쿠폰 재고 조회 실패: couponId={}", couponId, e);
            throw e;
        }
    }
}