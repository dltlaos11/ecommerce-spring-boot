package kr.hhplus.be.server.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.balance.application.ChargeBalanceCommand;
import kr.hhplus.be.server.common.lock.LockKeys;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;

class CreateOrderCommandTest {

    @Test
    @DisplayName("락 키: 상품마다 하나씩 + 주문한 사용자 하나")
    void 상품마다_키_하나씩과_사용자_키를_낸다() {
        CreateOrderCommand command = new CreateOrderCommand(new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(9L, 1), new OrderItemRequest(8L, 2)), null));

        assertThat(command.getLockKeys()).containsExactlyInAnyOrder(
                LockKeys.product(9L), LockKeys.product(8L), LockKeys.user(1L));
    }

    @Test
    @DisplayName("상품 구성이 달라도 겹치는 상품의 락 키는 같다 (재고 보호)")
    void 겹치는_상품은_같은_키를_공유한다() {
        // 과거 키(products:9 / products:8,9)는 서로 달라 두 주문이 서로를 막지 못했다
        CreateOrderCommand onlyNine = new CreateOrderCommand(new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(9L, 1)), null));
        CreateOrderCommand eightAndNine = new CreateOrderCommand(new CreateOrderRequest(2L,
                List.of(new OrderItemRequest(8L, 1), new OrderItemRequest(9L, 1)), null));

        assertThat(onlyNine.getLockKeys()).contains(LockKeys.product(9L));
        assertThat(eightAndNine.getLockKeys()).contains(LockKeys.product(9L));
    }

    @Test
    @DisplayName("같은 사용자의 주문은 상품이 달라도 사용자 키를 공유하고, 충전과도 같은 키다 (잔액·쿠폰 보호)")
    void 같은_사용자는_상품이_달라도_같은_키를_공유한다() {
        // 과거에는 주문이 사용자 키를 잡지 않아 같은 사용자의 동시 주문이 잔액을 덮어썼다
        CreateOrderCommand first = new CreateOrderCommand(new CreateOrderRequest(5L,
                List.of(new OrderItemRequest(2L, 1)), null));
        CreateOrderCommand second = new CreateOrderCommand(new CreateOrderRequest(5L,
                List.of(new OrderItemRequest(3L, 1)), null));

        assertThat(first.getLockKeys()).contains(LockKeys.user(5L));
        assertThat(second.getLockKeys()).contains(LockKeys.user(5L));
        assertThat(new ChargeBalanceCommand(5L, BigDecimal.valueOf(1000)).getLockKey())
                .isEqualTo(LockKeys.user(5L));
    }

    @Test
    @DisplayName("같은 상품이 여러 줄로 들어와도 상품 락 키는 한 번만 나온다")
    void 중복_상품은_키를_한_번만_낸다() {
        CreateOrderCommand command = new CreateOrderCommand(new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(9L, 1), new OrderItemRequest(9L, 2)), null));

        assertThat(command.getLockKeys()).containsExactly(LockKeys.product(9L), LockKeys.user(1L));
    }
}
