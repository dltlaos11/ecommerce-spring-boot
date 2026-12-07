package kr.hhplus.be.server.order.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import kr.hhplus.be.server.order.domain.OrderItem;

/**
 * 주문 항목 저장소 인터페이스 (Domain Layer)
 * N+1 문제 해결을 위한 배치 조회 메서드 추가
 */
public interface OrderItemRepository {

    Optional<OrderItem> findById(Long id);

    List<OrderItem> findByOrderId(Long orderId);

    List<OrderItem> findByProductId(Long productId);

    OrderItem save(OrderItem orderItem);

    void delete(OrderItem orderItem);

    void deleteById(Long id);

    void deleteByOrderId(Long orderId);

    List<OrderItem> findAll();

    /**
     * N+1 문제 해결: 여러 주문의 항목들을 한 번에 조회
     * 
     * @param orderIds 주문 ID 목록
     * @return 해당 주문들의 모든 항목
     */
    List<OrderItem> findByOrderIdIn(List<Long> orderIds);

    /**
     * 기간 내 판매 수량 상위 상품 (DB에서 집계)
     *
     * 과거에는 주문 항목 테이블 전체를 읽어(findAll) 자바에서 기간을 거르고 집계했다.
     * 주문이 쌓일수록 매 요청이 느려지고 메모리를 쓴다.
     */
    List<ProductSalesSummary> findTopSellingSince(LocalDateTime since, int limit);
}