package kr.hhplus.be.server.order.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;

class CreateOrderCommandTest {

    @Test
    @DisplayName("락 키는 주문 목록 하나가 아니라 상품마다 하나씩 나온다")
    void 상품마다_락_키를_하나씩_낸다() {
        CreateOrderCommand command = new CreateOrderCommand(new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(9L, 1), new OrderItemRequest(8L, 2)), null));

        assertThat(command.getLockKeys())
                .containsExactlyInAnyOrder("ecommerce:product:9", "ecommerce:product:8");
    }

    @Test
    @DisplayName("상품 구성이 달라도 겹치는 상품의 락 키는 같다")
    void 겹치는_상품은_같은_키를_공유한다() {
        // 과거 키(products:9 / products:8,9)는 서로 달라 두 주문이 서로를 막지 못했다
        CreateOrderCommand onlyNine = new CreateOrderCommand(new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(9L, 1)), null));
        CreateOrderCommand eightAndNine = new CreateOrderCommand(new CreateOrderRequest(2L,
                List.of(new OrderItemRequest(8L, 1), new OrderItemRequest(9L, 1)), null));

        assertThat(eightAndNine.getLockKeys()).containsAll(onlyNine.getLockKeys());
    }

    @Test
    @DisplayName("같은 상품이 여러 줄로 들어와도 락 키는 한 번만 나온다")
    void 중복_상품은_키를_한_번만_낸다() {
        CreateOrderCommand command = new CreateOrderCommand(new CreateOrderRequest(1L,
                List.of(new OrderItemRequest(9L, 1), new OrderItemRequest(9L, 2)), null));

        assertThat(command.getLockKeys()).containsExactly("ecommerce:product:9");
    }
}
