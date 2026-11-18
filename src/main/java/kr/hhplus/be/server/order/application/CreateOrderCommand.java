package kr.hhplus.be.server.order.application;

import java.util.ArrayList;
import java.util.List;

import kr.hhplus.be.server.common.lock.LockKeys;
import kr.hhplus.be.server.common.lock.Lockable;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;

/**
 * 주문 생성 커맨드
 *
 * 락 키를 커맨드(메서드 인자)가 직접 제공하는 무상태 방식
 *
 * 주문은 두 종류의 공유 자원을 바꾸므로 두 종류의 키를 모두 잡는다.
 * 1. 상품 재고 → 상품마다 키 하나씩
 *    과거에는 상품 목록 전체를 키 하나로 만들어(products:9 / products:8,9), 상품이 겹쳐도
 *    목록이 다르면 서로 막지 못했다 (실측: 판매 40개 중 18개 재고 차감 분실).
 * 2. 사용자 잔액·보유 쿠폰 → 사용자 키
 *    과거에는 사용자 키를 잡지 않아, 같은 사용자의 동시 주문이 잔액을 덮어쓰고
 *    쿠폰 한 장을 여러 주문에 썼다 (실측: 425,000원 결제에 잔액 120,000원 차감, 쿠폰 1장 2회 할인).
 *    충전(ChargeBalanceCommand)과 같은 키라서 충전과 주문 결제도 서로 막는다.
 *
 * Aspect가 키를 정렬해 항상 같은 순서로 획득하므로 데드락이 생기지 않는다.
 */
public record CreateOrderCommand(CreateOrderRequest request) implements Lockable {

    @Override
    public List<String> getLockKeys() {
        List<String> keys = new ArrayList<>();
        request.items().stream()
                .map(OrderItemRequest::productId)
                .distinct()
                .map(LockKeys::product)
                .forEach(keys::add);
        keys.add(LockKeys.user(request.userId()));
        return keys;
    }

    /**
     * 로그·예외 메시지용 표현. 실제 락은 {@link #getLockKeys()}로 자원마다 잡는다.
     */
    @Override
    public String getLockKey() {
        return String.join(",", getLockKeys());
    }
}
