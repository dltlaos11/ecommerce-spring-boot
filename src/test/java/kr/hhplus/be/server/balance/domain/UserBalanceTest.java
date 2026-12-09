package kr.hhplus.be.server.balance.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import kr.hhplus.be.server.balance.exception.InsufficientBalanceException;
import kr.hhplus.be.server.balance.exception.InvalidChargeAmountException;

/**
 * 잔액 충전·차감 규칙
 *
 * 1회 충전 1,000 ~ 1,000,000원, 보유 한도 10,000,000원.
 */
@DisplayName("잔액 충전·차감 규칙")
class UserBalanceTest {

    @Test
    @DisplayName("충전하면 잔액이 늘어난다")
    void 충전() {
        UserBalance balance = new UserBalance(1L);

        balance.charge(new BigDecimal("50000"));
        balance.charge(new BigDecimal("30000"));

        assertThat(balance.getBalance()).isEqualByComparingTo("80000");
    }

    @Test
    @DisplayName("1회 충전 금액은 1,000원 이상 1,000,000원 이하다 (경계 포함)")
    void 충전_금액_범위() {
        UserBalance balance = new UserBalance(1L);

        balance.charge(new BigDecimal("1000"));
        balance.charge(new BigDecimal("1000000"));
        assertThat(balance.getBalance()).isEqualByComparingTo("1001000");

        assertThatThrownBy(() -> balance.charge(new BigDecimal("999")))
                .isInstanceOf(InvalidChargeAmountException.class);
        assertThatThrownBy(() -> balance.charge(new BigDecimal("1000001")))
                .isInstanceOf(InvalidChargeAmountException.class);
        assertThatThrownBy(() -> balance.charge(null))
                .isInstanceOf(InvalidChargeAmountException.class);
        assertThat(balance.getBalance()).isEqualByComparingTo("1001000");
    }

    @Test
    @DisplayName("충전 후 잔액이 보유 한도를 넘으면 실패하고 잔액은 그대로다")
    void 보유_한도() {
        UserBalance balance = new UserBalance(1L);
        for (int i = 0; i < 10; i++) {
            balance.charge(new BigDecimal("1000000")); // 정확히 한도 10,000,000원까지는 된다
        }

        assertThatThrownBy(() -> balance.charge(new BigDecimal("1000")))
                .isInstanceOf(InvalidChargeAmountException.class);
        assertThat(balance.getBalance()).isEqualByComparingTo(UserBalance.MAX_BALANCE_LIMIT);
    }

    @Test
    @DisplayName("차감하면 잔액이 줄고, 잔액 전부를 쓸 수 있다")
    void 차감() {
        UserBalance balance = new UserBalance(1L);
        balance.charge(new BigDecimal("50000"));

        balance.deduct(new BigDecimal("20000"));
        assertThat(balance.getBalance()).isEqualByComparingTo("30000");

        balance.deduct(new BigDecimal("30000"));
        assertThat(balance.getBalance()).isZero();
    }

    @Test
    @DisplayName("잔액보다 많이 차감하면 실패하고 잔액은 그대로다")
    void 잔액_부족() {
        UserBalance balance = new UserBalance(1L);
        balance.charge(new BigDecimal("10000"));

        assertThatThrownBy(() -> balance.deduct(new BigDecimal("10001")))
                .isInstanceOf(InsufficientBalanceException.class);
        assertThat(balance.getBalance()).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("0원 이하는 차감할 수 없다")
    void 차감_금액은_양수() {
        UserBalance balance = new UserBalance(1L);
        balance.charge(new BigDecimal("10000"));

        assertThatThrownBy(() -> balance.deduct(BigDecimal.ZERO)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> balance.deduct(null)).isInstanceOf(IllegalArgumentException.class);
        assertThat(balance.getBalance()).isEqualByComparingTo("10000");
    }
}
