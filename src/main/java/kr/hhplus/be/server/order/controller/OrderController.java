package kr.hhplus.be.server.order.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.common.swagger.ApiErrorCodes;
import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.order.application.CreateOrderCommand;
import kr.hhplus.be.server.order.application.CreateOrderUseCase;
import kr.hhplus.be.server.order.application.GetOrdersUseCase;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestController
@RequestMapping("/api/v1/orders")
@Tag(name = "주문 관리", description = "주문 생성, 조회 API")
@RequiredArgsConstructor
public class OrderController {

  private final CreateOrderUseCase createOrderUseCase;
  private final GetOrdersUseCase getOrdersUseCase;

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "주문 생성", description = """
      상품을 주문하고 결제까지 처리합니다. 쿠폰 적용이 가능합니다.

      **원자성**: 재고 차감 · 잔액 차감 · 쿠폰 사용 · 주문 저장이 하나의 트랜잭션입니다.
      하나라도 실패하면 전부 롤백되어 부분 결제가 발생하지 않습니다.

      **동시성**: 주문 상품마다 `ecommerce:product:{productId}` 분산락을 정렬 순서로 모두 획득하고,
      재고는 `UPDATE ... WHERE stock >= 수량` 원자적 쿼리로 차감합니다(이중 방어).
      상품이 하나라도 겹치는 주문끼리는 직렬화되고, 겹치지 않으면 병렬로 처리됩니다.

      **커밋 후 처리**: 주문이 커밋된 뒤에 상품 랭킹 집계(Redis ZSet)와
      데이터 플랫폼 전송(Kafka `order-completed`)이 실행됩니다. 실패한 주문은 집계·전송되지 않습니다.

      **실패**: 재고 부족 `INSUFFICIENT_STOCK` / 잔액 부족 `INSUFFICIENT_BALANCE` / 쿠폰 사용 불가
      """)
  @ApiErrorCodes({ ErrorCode.PRODUCT_NOT_FOUND, ErrorCode.INSUFFICIENT_STOCK, ErrorCode.INSUFFICIENT_BALANCE, ErrorCode.COUPON_NOT_FOUND, ErrorCode.COUPON_NOT_APPLICABLE, ErrorCode.COUPON_EXPIRED, ErrorCode.MINIMUM_ORDER_AMOUNT_NOT_MET, ErrorCode.COUPON_ALREADY_USED, ErrorCode.LOCK_ACQUISITION_FAILED })
  public CommonResponse<OrderResponse> createOrder(@Valid @RequestBody CreateOrderRequest request) {
    OrderResponse response = createOrderUseCase.execute(new CreateOrderCommand(request));

    return CommonResponse.success(response);
  }

  @GetMapping("/{orderId}")
  @Operation(summary = "주문 상세 조회", description = "특정 주문의 상세 정보를 조회합니다.")
  @ApiErrorCodes({ ErrorCode.ORDER_NOT_FOUND })
  public CommonResponse<OrderResponse> getOrder(
      @Parameter(description = "주문 ID", example = "1001", required = true) @PathVariable Long orderId) {

    OrderResponse response = getOrdersUseCase.execute(orderId);

    return CommonResponse.success(response);
  }

  @GetMapping("/users/{userId}")
  @Operation(summary = "사용자 주문 목록 조회", description = "특정 사용자의 모든 주문 목록을 조회합니다.")
  public CommonResponse<List<OrderResponse>> getUserOrders(
      @Parameter(description = "사용자 ID", example = "1", required = true) @PathVariable Long userId) {


    List<OrderResponse> responses = getOrdersUseCase.executeUserOrders(userId);

    return CommonResponse.success(responses);
  }
}