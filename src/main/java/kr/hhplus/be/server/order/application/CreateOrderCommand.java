package kr.hhplus.be.server.order.application;

import java.util.stream.Collectors;

import kr.hhplus.be.server.common.lock.Lockable;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;

/**
 * 주문 생성 커맨드
 *
 * 락 키를 커맨드(메서드 인자)가 직접 제공하는 무상태 방식
 *
 * 키 기준이 사용자가 아니라 "주문 대상 상품"인 이유:
 * 주문은 여러 사용자가 같은 상품 재고를 놓고 경쟁하므로, 사용자별로 락을 걸면
 * 재고에 대한 동시 접근을 전혀 막지 못한다. 또한 execute가 @Transactional이므로
 * 재고 차감은 커밋 시점에야 확정된다 - 트랜잭션 전체를 감싸는 이 락이 없으면
 * 하위 서비스의 락은 커밋 전에 풀려 lost update가 발생한다.
 *
 * 상품 ID를 정렬해 키를 만들어 락 획득 순서를 고정한다(데드락 방지).
 */
public record CreateOrderCommand(CreateOrderRequest request) implements Lockable {

    @Override
    public String getLockKey() {
        String productIds = request.items().stream()
                .map(OrderItemRequest::productId)
                .distinct()
                .sorted()
                .map(String::valueOf)
                .collect(Collectors.joining(","));

        return "ecommerce:order:products:" + productIds;
    }
}
