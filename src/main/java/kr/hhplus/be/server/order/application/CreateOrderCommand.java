package kr.hhplus.be.server.order.application;

import java.util.List;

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
 * 재고에 대한 동시 접근을 전혀 막지 못한다.
 *
 * 상품마다 키를 하나씩 내는 이유:
 * 과거에는 상품 목록 전체를 키 하나로 만들었다(products:9 / products:8,9).
 * 그러면 상품 9를 함께 사는 두 주문이라도 목록이 다르면 다른 락이 되어 서로 막지 못했고,
 * 실측에서 판매 40개 중 18개의 재고 차감이 사라졌다.
 * 상품별 키를 모두 잡으면 상품이 하나라도 겹치는 주문끼리는 반드시 직렬화되고,
 * 겹치지 않는 주문끼리는 병렬로 처리된다.
 */
public record CreateOrderCommand(CreateOrderRequest request) implements Lockable {

    private static final String PRODUCT_LOCK_PREFIX = "ecommerce:product:";

    @Override
    public List<String> getLockKeys() {
        return request.items().stream()
                .map(OrderItemRequest::productId)
                .distinct()
                .map(productId -> PRODUCT_LOCK_PREFIX + productId)
                .toList();
    }

    /**
     * 로그·예외 메시지용 표현. 실제 락은 {@link #getLockKeys()}로 상품마다 잡는다.
     */
    @Override
    public String getLockKey() {
        return String.join(",", getLockKeys());
    }
}
