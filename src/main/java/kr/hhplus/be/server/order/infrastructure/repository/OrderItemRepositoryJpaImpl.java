package kr.hhplus.be.server.order.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import kr.hhplus.be.server.order.domain.OrderItem;
import kr.hhplus.be.server.order.repository.OrderItemRepository;
import kr.hhplus.be.server.order.repository.ProductSalesSummary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Repository 구현체 분리
 * Entity-Domain 통합으로 변환 로직 없음
 * N+1 문제 해결을 위한 배치 조회 메서드 구현
 *
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class OrderItemRepositoryJpaImpl implements OrderItemRepository {

    private final OrderItemJpaRepository jpaRepository;

    @Override
    public Optional<OrderItem> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public List<OrderItem> findByOrderId(Long orderId) {
        return jpaRepository.findByOrderId(orderId);
    }

    @Override
    public List<OrderItem> findByProductId(Long productId) {
        return jpaRepository.findByProductId(productId);
    }

    @Override
    public List<OrderItem> findByOrderIdIn(List<Long> orderIds) {
        return jpaRepository.findByOrderIdIn(orderIds);
    }

    @Override
    public List<ProductSalesSummary> findTopSellingSince(LocalDateTime since, int limit) {
        return jpaRepository.findTopSellingSince(since, PageRequest.of(0, limit));
    }

    @Override
    public OrderItem save(OrderItem orderItem) {
        log.debug("주문 항목 저장: orderId = {}, productId = {}, quantity = {}",
                orderItem.getOrderId(), orderItem.getProductId(), orderItem.getQuantity());

        return jpaRepository.save(orderItem);
    }

    @Override
    public void delete(OrderItem orderItem) {
        jpaRepository.delete(orderItem);
        log.debug("주문 항목 삭제: id = {}", orderItem.getId());
    }

    @Override
    public void deleteById(Long id) {
        jpaRepository.deleteById(id);
        log.debug("주문 항목 삭제: id = {}", id);
    }

    @Override
    public void deleteByOrderId(Long orderId) {
        jpaRepository.deleteByOrderId(orderId);
        log.debug("주문별 항목 삭제: orderId = {}", orderId);
    }

    @Override
    public List<OrderItem> findAll() {
        return jpaRepository.findAll();
    }
}