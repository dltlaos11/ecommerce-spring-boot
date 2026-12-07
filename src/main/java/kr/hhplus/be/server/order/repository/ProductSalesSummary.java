package kr.hhplus.be.server.order.repository;

import java.math.BigDecimal;

/**
 * 기간 내 상품별 판매 집계 (OrderItemRepository.findTopSellingSince 결과)
 *
 * 상품명·가격은 주문 시점에 주문 항목에 복사된 값이다(상품 정보가 바뀌어도 당시 기록 유지).
 * 기간 안에 가격이 바뀌었다면 그중 하나(MAX)가 쓰인다.
 */
public record ProductSalesSummary(
        Long productId,
        String productName,
        BigDecimal productPrice,
        Long totalQuantity,
        BigDecimal totalAmount) {
}
