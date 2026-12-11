package kr.hhplus.be.server.order.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import kr.hhplus.be.server.balance.exception.InsufficientBalanceException;
import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.balance.service.BalanceService;
import kr.hhplus.be.server.coupon.dto.CouponValidationResponse;
import kr.hhplus.be.server.coupon.service.CouponService;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.order.dto.OrderResponse;
import kr.hhplus.be.server.order.service.OrderService;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.product.exception.InsufficientStockException;
import kr.hhplus.be.server.product.service.ProductService;

/**
 * CreateOrderUseCase 단위 테스트 - 최종 수정 버전
 * 
 * 핵심 비즈니스 워크플로우:
 * 1. 재고 검증 → 2. 총 금액 계산 → 3. 쿠폰 할인 → 4. 잔액 결제 → 5. 재고 차감 → 6. 쿠폰 사용 → 7. 주문 생성
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("CreateOrderUseCase 단위 테스트")
class CreateOrderUseCaseTest {

    @Mock
    private OrderService orderService;

    @Mock
    private ProductService productService;

    @Mock
    private BalanceService balanceService;

    @Mock
    private CouponService couponService;

    @org.mockito.Spy
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate =
            new org.springframework.transaction.support.TransactionTemplate(
                    org.mockito.Mockito.mock(org.springframework.transaction.PlatformTransactionManager.class));

    @InjectMocks
    private CreateOrderUseCase createOrderUseCase;

    @Test
    @DisplayName("주문 생성 성공 - 쿠폰 없는 일반 주문")
    void 주문생성_성공_일반주문() {
        // Given
        Long userId = 1L;
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(new OrderItemRequest(1L, 2)),
                null // 쿠폰 없음
        );

        // 상품 조회 Mock - 여러 번 호출될 수 있음
        ProductResponse product = new ProductResponse(1L, "테스트 노트북",
                new BigDecimal("50000"), 10, LocalDateTime.now());
        when(productService.getProduct(1L)).thenReturn(product);


        // 주문 서비스 Mock
        OrderResponse expectedResponse = createOrderResponse(1L, "ORD-001", userId,
                new BigDecimal("100000"), BigDecimal.ZERO, new BigDecimal("100000"));
        when(orderService.createOrderWithProductInfo(
                anyString(),
                eq(request),
                eq(new BigDecimal("100000")),
                eq(BigDecimal.ZERO),
                eq(new BigDecimal("100000")),
                any(Map.class))).thenReturn(expectedResponse);

        // When
        OrderResponse response = createOrderUseCase.execute(new CreateOrderCommand(request));

        // Then
        assertThat(response).isNotNull();
        assertThat(response.orderId()).isEqualTo(1L);
        assertThat(response.userId()).isEqualTo(userId);
        assertThat(response.totalAmount()).isEqualByComparingTo(new BigDecimal("100000"));
        assertThat(response.finalAmount()).isEqualByComparingTo(new BigDecimal("100000"));

        // 워크플로우 검증 - 각 단계별 호출 확인
        verify(productService).getProduct(1L); // 상품 정보는 한 번만 조회하고 재고 거절·금액 계산·주문 저장에 재사용
        // 결제 이력과 주문이 같은 주문 번호를 쓴다 (과거에는 결제 이력에 TEMP_{사용자}_{시각}이 남았다)
        ArgumentCaptor<String> paidOrderNumber = ArgumentCaptor.forClass(String.class);
        verify(balanceService).deductBalance(eq(userId), eq(new BigDecimal("100000")), paidOrderNumber.capture());
        assertThat(paidOrderNumber.getValue()).startsWith("ORD-");
        verify(productService).reduceStock(1L, 2);
        verify(orderService).createOrderWithProductInfo(eq(paidOrderNumber.getValue()), any(), any(), any(), any(), any());

        // 쿠폰 서비스는 호출되지 않아야 함
        verifyNoInteractions(couponService);
    }

    @Test
    @DisplayName("주문 생성 성공 - 쿠폰 적용 주문")
    void 주문생성_성공_쿠폰적용() {
        // Given
        Long userId = 1L;
        Long couponId = 10L;
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(new OrderItemRequest(1L, 2)),
                couponId);

        // 상품 조회 Mock
        ProductResponse product = new ProductResponse(1L, "테스트 상품",
                new BigDecimal("75000"), 5, LocalDateTime.now());
        when(productService.getProduct(1L)).thenReturn(product);

        // 쿠폰 검증 및 할인 Mock
        CouponValidationResponse couponValidation = new CouponValidationResponse(
                couponId, userId, true, new BigDecimal("15000"), new BigDecimal("135000"), null);
        when(couponService.validateAndCalculateDiscount(userId, couponId, new BigDecimal("150000")))
                .thenReturn(couponValidation);

        // 잔액 검증 Mock (할인된 금액으로)

        // 주문 서비스 Mock
        OrderResponse expectedResponse = createOrderResponse(1L, "ORD-002", userId,
                new BigDecimal("150000"), new BigDecimal("15000"), new BigDecimal("135000"));
        when(orderService.createOrderWithProductInfo(
                anyString(),
                eq(request),
                eq(new BigDecimal("150000")),
                eq(new BigDecimal("15000")),
                eq(new BigDecimal("135000")),
                any(Map.class))).thenReturn(expectedResponse);

        // When
        OrderResponse response = createOrderUseCase.execute(new CreateOrderCommand(request));

        // Then
        assertThat(response).isNotNull();
        assertThat(response.totalAmount()).isEqualByComparingTo(new BigDecimal("150000"));
        assertThat(response.discountAmount()).isEqualByComparingTo(new BigDecimal("15000"));
        assertThat(response.finalAmount()).isEqualByComparingTo(new BigDecimal("135000"));

        // 쿠폰 워크플로우 검증
        verify(couponService).validateAndCalculateDiscount(userId, couponId, new BigDecimal("150000"));
        verify(balanceService).deductBalance(eq(userId), eq(new BigDecimal("135000")), anyString());
        verify(couponService).useCoupon(userId, couponId, new BigDecimal("150000"));
        verify(orderService).createOrderWithProductInfo(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("주문 생성 실패 - 재고 부족")
    void 주문생성_실패_재고부족() {
        // Given
        CreateOrderRequest request = new CreateOrderRequest(
                1L,
                List.of(new OrderItemRequest(1L, 5)), // 5개 주문
                null);

        ProductResponse product = new ProductResponse(1L, "재고부족상품",
                new BigDecimal("50000"), 3, LocalDateTime.now()); // 재고 3개만
        when(productService.getProduct(1L)).thenReturn(product);

        // When & Then
        assertThatThrownBy(() -> createOrderUseCase.execute(new CreateOrderCommand(request)))
                .isInstanceOf(InsufficientStockException.class);
        verify(productService, never()).hasEnoughStock(anyLong(), anyInt()); // 상품 정보(캐시)의 재고로 거절, DB를 다시 읽지 않는다

        // 재고 검증에서 실패하므로 나머지는 호출되지 않음
        verify(productService).getProduct(1L);
        verifyNoMoreInteractions(productService, balanceService, couponService, orderService);
    }

    @Test
    @DisplayName("주문 생성 실패 - 잔액 부족")
    void 주문생성_실패_잔액부족() {
        // Given
        Long userId = 1L;
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(new OrderItemRequest(1L, 2)),
                null);

        // 재고는 충분하지만 잔액이 부족한 상황
        ProductResponse product = new ProductResponse(1L, "고가상품",
                new BigDecimal("100000"), 10, LocalDateTime.now());
        when(productService.getProduct(1L)).thenReturn(product);
        // 잔액 확인은 원자적 차감이 한다 (따로 먼저 조회하지 않는다)
        doThrow(new InsufficientBalanceException(ErrorCode.INSUFFICIENT_BALANCE))
                .when(balanceService).deductBalance(eq(userId), eq(new BigDecimal("200000")), anyString());

        // When & Then
        assertThatThrownBy(() -> createOrderUseCase.execute(new CreateOrderCommand(request)))
                .isInstanceOf(InsufficientBalanceException.class);

        // 잔액 검증에서 실패하므로 실제 차감은 호출되지 않음
        verify(productService).getProduct(1L); // 상품 정보는 한 번만 조회하고 재고 거절·금액 계산·주문 저장에 재사용
        verify(productService, never()).reduceStock(anyLong(), anyInt());
        verifyNoInteractions(orderService);
        verify(productService, never()).reduceStock(anyLong(), anyInt());
        verifyNoMoreInteractions(orderService);
    }

    @Test
    @DisplayName("주문 생성 실패 - 쿠폰 사용 불가")
    void 주문생성_실패_쿠폰사용불가() {
        // Given
        Long userId = 1L;
        Long couponId = 10L;
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(new OrderItemRequest(1L, 1)),
                couponId);

        ProductResponse product = new ProductResponse(1L, "상품",
                new BigDecimal("50000"), 10, LocalDateTime.now());
        when(productService.getProduct(1L)).thenReturn(product);

        // 쿠폰 검증 실패
        CouponValidationResponse couponValidation = new CouponValidationResponse(
                couponId, userId, false, BigDecimal.ZERO, new BigDecimal("50000"),
                "최소 주문 금액을 만족하지 않습니다");
        when(couponService.validateAndCalculateDiscount(userId, couponId, new BigDecimal("50000")))
                .thenReturn(couponValidation);

        // When & Then
        assertThatThrownBy(() -> createOrderUseCase.execute(new CreateOrderCommand(request)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("쿠폰을 사용할 수 없습니다: 최소 주문 금액을 만족하지 않습니다");

        // 쿠폰 검증에서 실패하므로 나머지는 호출되지 않음
        verify(productService).getProduct(1L); // 상품 정보는 한 번만 조회하고 재고 거절·금액 계산·주문 저장에 재사용
        verify(couponService).validateAndCalculateDiscount(userId, couponId, new BigDecimal("50000"));
        verifyNoMoreInteractions(balanceService, orderService);
    }

    @Test
    @DisplayName("주문 생성 성공 - 여러 상품 주문")
    void 주문생성_성공_여러상품() {
        // Given
        Long userId = 1L;
        CreateOrderRequest request = new CreateOrderRequest(
                userId,
                List.of(
                        new OrderItemRequest(1L, 1), // 50000원 상품 1개
                        new OrderItemRequest(2L, 2) // 30000원 상품 2개
                ),
                null);

        // 상품 Mock 설정
        ProductResponse product1 = new ProductResponse(1L, "상품1",
                new BigDecimal("50000"), 10, LocalDateTime.now());
        ProductResponse product2 = new ProductResponse(2L, "상품2",
                new BigDecimal("30000"), 5, LocalDateTime.now());

        when(productService.getProduct(1L)).thenReturn(product1);
        when(productService.getProduct(2L)).thenReturn(product2);

        // 총 금액: 50000 + (30000 * 2) = 110000

        OrderResponse expectedResponse = createOrderResponse(1L, "ORD-003", userId,
                new BigDecimal("110000"), BigDecimal.ZERO, new BigDecimal("110000"));
        when(orderService.createOrderWithProductInfo(any(), any(), any(), any(), any(), any()))
                .thenReturn(expectedResponse);

        // When
        OrderResponse response = createOrderUseCase.execute(new CreateOrderCommand(request));

        // Then
        assertThat(response).isNotNull();
        assertThat(response.finalAmount()).isEqualByComparingTo(new BigDecimal("110000"));

        // 모든 상품에 대해 검증 - 각 상품이 3번씩 호출됨 (validate, calculate, getMap)
        verify(productService).getProduct(1L); // 상품 정보는 한 번만 조회하고 재고 거절·금액 계산·주문 저장에 재사용
        verify(productService).getProduct(2L); // 상품 정보는 한 번만 조회하고 재고 거절·금액 계산·주문 저장에 재사용
        verify(productService).reduceStock(1L, 1);
        verify(productService).reduceStock(2L, 2);
        verify(balanceService).deductBalance(eq(userId), eq(new BigDecimal("110000")), anyString());
    }

    @Test
    @DisplayName("워크플로우 순서 검증 - 비즈니스 로직이 올바른 순서로 실행된다")
    void 워크플로우순서_검증() {
        // Given
        CreateOrderRequest request = new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(1L, 1)), null);

        ProductResponse product = new ProductResponse(1L, "상품",
                new BigDecimal("50000"), 10, LocalDateTime.now());
        when(productService.getProduct(1L)).thenReturn(product);

        OrderResponse expectedResponse = createOrderResponse(1L, "ORD-004", 1L,
                new BigDecimal("50000"), BigDecimal.ZERO, new BigDecimal("50000"));
        when(orderService.createOrderWithProductInfo(any(), any(), any(), any(), any(), any()))
                .thenReturn(expectedResponse);

        // When
        createOrderUseCase.execute(new CreateOrderCommand(request));

        // Then: 핵심 워크플로우 순서 (상품 조회 → 결제 → 재고 차감 → 주문 저장)
        var inOrder = inOrder(productService, balanceService, orderService);

        // 1. 상품 정보 조회 (재고 빠른 거절은 이 정보로)
        inOrder.verify(productService).getProduct(1L);

        // 2. 잔액 차감 (원자적 차감이 잔액 확인을 겸한다)
        inOrder.verify(balanceService).deductBalance(eq(1L), eq(new BigDecimal("50000")), anyString());

        // 3. 재고 차감
        inOrder.verify(productService).reduceStock(1L, 1);

        // 4. 주문 생성
        inOrder.verify(orderService).createOrderWithProductInfo(any(), any(), any(), any(), any(), any());
    }

    // ==================== 테스트 헬퍼 메서드들 ====================

    /**
     * 테스트용 OrderResponse 생성
     */
    private OrderResponse createOrderResponse(Long orderId, String orderNumber, Long userId,
            BigDecimal totalAmount, BigDecimal discountAmount,
            BigDecimal finalAmount) {
        return new OrderResponse(
                orderId,
                orderNumber,
                userId,
                totalAmount,
                discountAmount,
                finalAmount,
                "COMPLETED",
                LocalDateTime.now(),
                List.of() // 빈 주문 항목 (여기서는 중요하지 않음)
        );
    }
}