package kr.hhplus.be.server.coupon.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDateTime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.coupon.domain.Coupon.DiscountType;
import kr.hhplus.be.server.coupon.exception.CouponExpiredException;

/**
 * 쿠폰 할인 계산 (Coupon.calculateDiscountAmount)
 *
 * 과거에는 이 계산을 직접 검증하는 테스트가 없었다. ValidateCouponUseCaseTest에 "정률/정액 할인 계산 검증"이 있었지만
 * 서비스를 mock으로 바꾸고 mock이 돌려준 숫자를 다시 확인할 뿐이라, 계산이 틀려도 통과했다.
 */
@DisplayName("쿠폰 할인 계산")
class CouponTest {

    private static final LocalDateTime NEXT_WEEK = LocalDateTime.now().plusDays(7);

    @Test
    @DisplayName("정률 할인은 주문 금액에 비율을 곱한다")
    void 정률_할인() {
        Coupon coupon = coupon(DiscountType.PERCENTAGE, "10", null, "0", NEXT_WEEK);

        assertThat(coupon.calculateDiscountAmount(new BigDecimal("150000"))).isEqualByComparingTo("15000");
    }

    @Test
    @DisplayName("정률 할인이 최대 할인 금액을 넘으면 최대 할인 금액까지만 깎는다")
    void 정률_할인_상한() {
        Coupon coupon = coupon(DiscountType.PERCENTAGE, "10", "50000", "0", NEXT_WEEK);

        // 1,000,000 × 10% = 100,000 → 상한 50,000
        assertThat(coupon.calculateDiscountAmount(new BigDecimal("1000000"))).isEqualByComparingTo("50000");
    }

    @Test
    @DisplayName("정액 할인은 주문 금액과 상관없이 정해진 금액을 깎는다")
    void 정액_할인() {
        Coupon coupon = coupon(DiscountType.FIXED, "5000", null, "0", NEXT_WEEK);

        assertThat(coupon.calculateDiscountAmount(new BigDecimal("30000"))).isEqualByComparingTo("5000");
    }

    @Test
    @DisplayName("할인 금액은 주문 금액을 넘지 않는다 (결제 금액이 음수가 되면 안 된다)")
    void 할인은_주문_금액을_넘지_않는다() {
        Coupon coupon = coupon(DiscountType.FIXED, "10000", null, "0", NEXT_WEEK);

        assertThat(coupon.calculateDiscountAmount(new BigDecimal("8000"))).isEqualByComparingTo("8000");
    }

    @Test
    @DisplayName("주문 금액이 최소 주문 금액과 같으면 사용할 수 있다")
    void 최소_주문_금액_경계() {
        Coupon coupon = coupon(DiscountType.PERCENTAGE, "10", null, "100000", NEXT_WEEK);

        assertThat(coupon.calculateDiscountAmount(new BigDecimal("100000"))).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("주문 금액이 최소 주문 금액보다 적으면 사용할 수 없다")
    void 최소_주문_금액_미달() {
        Coupon coupon = coupon(DiscountType.PERCENTAGE, "10", null, "100000", NEXT_WEEK);

        assertThatThrownBy(() -> coupon.calculateDiscountAmount(new BigDecimal("99999")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("최소 주문 금액");
    }

    @Test
    @DisplayName("만료된 쿠폰은 사용할 수 없다")
    void 만료된_쿠폰() {
        Coupon coupon = coupon(DiscountType.FIXED, "5000", null, "0", LocalDateTime.now().minusDays(1));

        assertThatThrownBy(() -> coupon.calculateDiscountAmount(new BigDecimal("30000")))
                .isInstanceOf(CouponExpiredException.class);
    }

    private Coupon coupon(DiscountType type, String value, String maxDiscount, String minimumOrder,
            LocalDateTime expiredAt) {
        return new Coupon("테스트 쿠폰", type, new BigDecimal(value), 100,
                maxDiscount == null ? null : new BigDecimal(maxDiscount), new BigDecimal(minimumOrder), expiredAt);
    }
}
