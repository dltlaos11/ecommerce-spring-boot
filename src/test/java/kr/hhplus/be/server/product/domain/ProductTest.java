package kr.hhplus.be.server.product.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.product.exception.InsufficientStockException;

/**
 * 상품 재고 규칙 (Entity + Domain 통합: 재고 규칙은 엔티티가 직접 지킨다)
 */
@DisplayName("상품 재고 규칙")
class ProductTest {

    @Test
    @DisplayName("재고를 차감한다")
    void 재고_차감() {
        Product product = new Product("상품", new BigDecimal("10000"), 10);

        product.reduceStock(3);

        assertThat(product.getStockQuantity()).isEqualTo(7);
    }

    @Test
    @DisplayName("재고를 정확히 0까지 차감할 수 있다")
    void 재고_전부_차감() {
        Product product = new Product("상품", new BigDecimal("10000"), 3);

        product.reduceStock(3);

        assertThat(product.getStockQuantity()).isZero();
        assertThat(product.isAvailable()).isFalse();
    }

    @Test
    @DisplayName("재고보다 많이 차감하면 실패하고 재고는 그대로다")
    void 재고_부족() {
        Product product = new Product("상품", new BigDecimal("10000"), 3);

        assertThatThrownBy(() -> product.reduceStock(4)).isInstanceOf(InsufficientStockException.class);
        assertThat(product.getStockQuantity()).isEqualTo(3);
    }

    @Test
    @DisplayName("0개 이하는 차감할 수 없다")
    void 차감_수량은_양수() {
        Product product = new Product("상품", new BigDecimal("10000"), 3);

        assertThatThrownBy(() -> product.reduceStock(0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> product.reduceStock(-1)).isInstanceOf(IllegalArgumentException.class);
        assertThat(product.getStockQuantity()).isEqualTo(3);
    }

    @Test
    @DisplayName("재고가 요청 수량 이상이면 충분하다 (경계 포함)")
    void 재고_충분_여부() {
        Product product = new Product("상품", new BigDecimal("10000"), 5);

        assertThat(product.hasEnoughStock(5)).isTrue();
        assertThat(product.hasEnoughStock(6)).isFalse();
    }

    @Test
    @DisplayName("이름 없음·음수 가격·음수 재고로는 만들 수 없다")
    void 생성_검증() {
        assertThatThrownBy(() -> new Product(" ", new BigDecimal("10000"), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Product("상품", new BigDecimal("-1"), 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Product("상품", new BigDecimal("10000"), -1))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
