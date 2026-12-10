package kr.hhplus.be.server.order.application;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.balance.service.BalanceService;
import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.common.lock.DistributedLock;
import kr.hhplus.be.server.coupon.service.CouponService;
import kr.hhplus.be.server.order.domain.Order;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.order.dto.OrderResponse;
import kr.hhplus.be.server.order.service.OrderService;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.product.service.ProductService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 주문 생성 UseCase - OrderFacade 제거하고 직접 워크플로우 처리
 * 
 * 하나의 구체적인 요구사항: "사용자가 상품을 주문한다"
 * 
 * 멘토님 피드백 반영:
 * - 파사드 패턴 제거 (오버엔지니어링 방지)
 * - UseCase가 실제 비즈니스 워크플로우 수행
 * - 중간 계층 없이 직접 도메인 서비스들 조합
 */
@Slf4j
@UseCase
@RequiredArgsConstructor
public class CreateOrderUseCase {

    private final OrderService orderService;
    private final ProductService productService;
    private final BalanceService balanceService;
    private final CouponService couponService;
    private final TransactionTemplate transactionTemplate;

    /**
     * 주문 생성 유스케이스 실행
     *
     * 비즈니스 워크플로우:
     * 1. 재고 검증 → 2. 쿠폰 할인 계산 → 3. 잔액 결제 → 4. 재고 차감 → 5. 쿠폰 사용 → 6. 주문 생성
     *
     * 트랜잭션 경계: 잔액 차감·재고 차감·쿠폰 사용·주문 저장은 하나의 원자적 단위여야 한다
     * (예: 잔액 차감 후 재고 차감이 실패하면 전체 롤백 - 부분 결제 방지)
     *
     * 트랜잭션은 그 쓰기들만 감싼다(TransactionTemplate). 상품 정보(Redis 캐시)·재고·쿠폰 확인 같은 읽기와 검증은
     * 트랜잭션 밖에서 끝내, 그동안 DB 커넥션을 쥐지 않는다. 확인은 빠른 거절용이고 최종 판정은 쓰기 단계의
     * 조건부 원자적 UPDATE가 한다. 과거에는 메서드 전체에 @Transactional이 붙어 캐시 읽기 동안에도 커넥션을 쥐었다.
     *
     * 실행 순서: 분산락 획득(Aspect) → 읽기·검증 → 커넥션 획득·트랜잭션 시작 → 쓰기 → 커밋·커넥션 반납 → 락 해제
     */
    @DistributedLock(waitTime = 5000)
    public OrderResponse execute(CreateOrderCommand command) {
        CreateOrderRequest request = command.request();
        log.info("주문 생성 유스케이스 실행: userId = {}, 상품 {}개",
                request.userId(), request.items().size());

        try {
            // ── 읽기·검증 (트랜잭션 밖) ──
            // 1️⃣ 상품 정보 조회(캐시) + 재고 빠른 거절
            Map<Long, ProductResponse> productInfoMap = getProductInfoMap(request.items());
            rejectIfStockShort(request.items(), productInfoMap);

            // 2️⃣ 총 주문 금액 계산
            BigDecimal totalAmount = calculateTotalAmount(request.items(), productInfoMap);
            log.debug("총 주문 금액: {}", totalAmount);

            // 3️⃣ 쿠폰 할인 적용 (선택사항)
            BigDecimal discountAmount = BigDecimal.ZERO;
            if (request.couponId() != null) {
                discountAmount = applyCouponDiscount(request.userId(), request.couponId(), totalAmount);
                log.debug("쿠폰 할인 금액: {}", discountAmount);
            }

            // 4️⃣ 최종 결제 금액 계산
            BigDecimal finalAmount = totalAmount.subtract(discountAmount);
            log.debug("최종 결제 금액: {}", finalAmount);

            // ── 쓰기 (하나의 트랜잭션, DB 작업만) ──
            // 결제 이력과 주문이 같은 주문 번호를 쓰도록 저장 전에 만든다
            String orderNumber = Order.newOrderNumber();
            BigDecimal discount = discountAmount;
            OrderResponse orderResponse = transactionTemplate.execute(status -> {
                // 5️⃣ 잔액 결제 처리
                processPayment(request.userId(), finalAmount, orderNumber);

                // 6️⃣ 재고 차감 처리
                deductProductStock(request.items());

                // 7️⃣ 쿠폰 사용 처리 (있는 경우)
                if (request.couponId() != null) {
                    processCouponUsage(request.userId(), request.couponId(), totalAmount);
                }

                // 8️⃣ 주문 생성 (상품 정보 포함) + Outbox 기록
                return orderService.createOrderWithProductInfo(
                        orderNumber, request, totalAmount, discount, finalAmount, productInfoMap);
            });

            log.info("주문 생성 완료: 주문번호 = {}, 최종금액 = {}",
                    orderResponse.orderNumber(), finalAmount);

            return orderResponse;

        } catch (Exception e) {
            log.error("주문 생성 실패: userId = {}, 에러 = {}", request.userId(), e.getMessage());
            throw e;
        }
    }

    // ==================== 내부 헬퍼 메서드들 ====================

    /**
     * 1단계: 재고 빠른 거절 - 이미 조회한 상품 정보(캐시)의 재고로 판단한다
     *
     * 최종 판정은 쓰기 단계의 조건부 원자적 UPDATE가 하므로, 여기서는 DB를 다시 읽지 않는다.
     * 캐시 재고가 실제보다 많아 통과하더라도 UPDATE가 거부하고 트랜잭션 전체가 롤백된다.
     * 과거에는 상품마다 캐시 조회 + DB 조회(hasEnoughStock) + 캐시 재조회(상품 정보 맵)를 해서,
     * 분산락을 쥔 채로 상품 수만큼 DB를 더 읽었다.
     */
    private void rejectIfStockShort(List<OrderItemRequest> items, Map<Long, ProductResponse> productInfoMap) {
        for (OrderItemRequest item : items) {
            ProductResponse product = productInfoMap.get(item.productId());

            if (product.stockQuantity() < item.quantity()) {
                throw new kr.hhplus.be.server.product.exception.InsufficientStockException(
                        ErrorCode.INSUFFICIENT_STOCK,
                        String.format("상품 '%s'의 재고가 부족합니다. 요청: %d, 재고: %d",
                                product.name(), item.quantity(), product.stockQuantity()));
            }
        }
    }

    /**
     * 2단계: 총 주문 금액 계산
     */
    private BigDecimal calculateTotalAmount(List<OrderItemRequest> items, Map<Long, ProductResponse> productInfoMap) {
        return items.stream()
                .map(item -> productInfoMap.get(item.productId()).price().multiply(new BigDecimal(item.quantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /**
     * 3단계: 쿠폰 할인 적용
     */
    private BigDecimal applyCouponDiscount(Long userId, Long couponId, BigDecimal totalAmount) {
        // 쿠폰 검증 및 할인 금액 계산
        var validation = couponService.validateAndCalculateDiscount(userId, couponId, totalAmount);

        if (!validation.usable()) {
            throw new IllegalArgumentException("쿠폰을 사용할 수 없습니다: " + validation.reason());
        }

        return validation.discountAmount();
    }

    /**
     * 4단계: 잔액 결제 처리
     */
    private void processPayment(Long userId, BigDecimal amount, String orderNumber) {
        // 잔액 확인은 원자적 차감("잔액이 충분할 때만 빼라")이 한다. 따로 먼저 조회하지 않는다.
        balanceService.deductBalance(userId, amount, orderNumber);
    }

    /**
     * 5단계: 재고 차감 처리
     */
    private void deductProductStock(List<OrderItemRequest> items) {
        for (OrderItemRequest item : items) {
            productService.reduceStock(item.productId(), item.quantity());
        }
    }

    /**
     * 6단계: 쿠폰 사용 처리
     */
    private void processCouponUsage(Long userId, Long couponId, BigDecimal totalAmount) {
        couponService.useCoupon(userId, couponId, totalAmount);
    }

    /**
     * 상품 정보 맵 생성 (미리 조회해서 Service에 전달)
     */
    private Map<Long, ProductResponse> getProductInfoMap(List<OrderItemRequest> items) {
        return items.stream()
                .collect(Collectors.toMap(
                        OrderItemRequest::productId,
                        item -> productService.getProduct(item.productId()),
                        (existing, replacement) -> existing // 중복 시 기존 값 유지
                ));
    }
}