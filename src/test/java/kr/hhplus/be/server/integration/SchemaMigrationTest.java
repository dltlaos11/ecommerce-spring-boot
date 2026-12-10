package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/**
 * 마이그레이션 스크립트 검증
 *
 * 모든 통합 테스트가 운영과 같은 경로(Flyway가 스키마를 만들고 Hibernate는 validate만)로 뜬다.
 * 이 테스트는 그중 가장 작은 단위(JPA만)로 "빈 DB에 마이그레이션 → validate 통과"와,
 * 엔티티에 선언하지 않아도 스크립트에 있어야 하는 유니크 제약을 명시적으로 확인한다.
 */
@DataJpaTest(properties = {
        "spring.flyway.enabled=true",
        "spring.jpa.hibernate.ddl-auto=validate"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Testcontainers
class SchemaMigrationTest {

    // 재사용 컨테이너는 다른 테스트가 만든 테이블이 남아 있어 Flyway가 거부한다. 매번 빈 DB로 띄운다.
    @Container
    @ServiceConnection
    static MySQLContainer<?> mysql = new MySQLContainer<>(DockerImageName.parse("mysql:8.0"))
            .withDatabaseName("migration_check");

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("빈 DB에 마이그레이션을 적용하면 엔티티 검증(validate)을 통과한다")
    void 마이그레이션_적용_후_엔티티_검증을_통과한다() {
        Integer applied = jdbcTemplate.queryForObject(
                "select count(*) from flyway_schema_history where success = 1", Integer.class);

        assertThat(applied).isGreaterThanOrEqualTo(1);
    }

    @Test
    @DisplayName("중복 방지에 쓰는 유니크 제약이 스크립트로 만들어진다")
    void 중복_방지_유니크_제약이_존재한다() {
        List<String> uniqueIndexes = jdbcTemplate.queryForList("""
                select distinct index_name from information_schema.statistics
                where table_schema = database() and non_unique = 0 and index_name <> 'PRIMARY'
                """, String.class);

        assertThat(uniqueIndexes).contains(
                "idx_user_coupon_unique",      // 사용자당 같은 쿠폰 한 장 (비동기 발급 멱등성)
                "idx_user_balances_user_id",   // 사용자당 잔액 행 하나
                "idx_payments_order_id",       // 주문당 결제 하나
                "idx_orders_order_number");
    }

    @Test
    @DisplayName("깨지면 안 되는 불변식이 CHECK 제약으로 만들어진다")
    void 불변식_CHECK_제약이_존재한다() {
        List<String> checks = jdbcTemplate.queryForList("""
                select constraint_name from information_schema.check_constraints
                where constraint_schema = database()
                """, String.class);

        assertThat(checks).contains(
                "chk_products_stock_non_negative",
                "chk_products_price_non_negative",
                "chk_user_balances_non_negative",
                "chk_coupons_issued_within_total",
                "chk_order_items_quantity_positive");
    }

    @Test
    @DisplayName("애플리케이션의 조건을 거치지 않은 UPDATE도 재고·잔액을 음수로 만들 수 없다")
    void CHECK_제약은_조건_없는_UPDATE도_거부한다() {
        jdbcTemplate.update("insert into products (name, price, stock_quantity, created_at, updated_at) "
                + "values ('재고1', 1000, 1, now(6), now(6))");
        jdbcTemplate.update("insert into user_balances (user_id, balance, created_at, updated_at) "
                + "values (1, 500, now(6), now(6))");

        // 운영 코드의 조건부 UPDATE("stock_quantity >= ?")를 빼고 바로 깎는 경로를 흉내 낸다
        assertThatThrownBy(() -> jdbcTemplate.update(
                "update products set stock_quantity = stock_quantity - 2 where name = '재고1'"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_products_stock_non_negative");
        assertThatThrownBy(() -> jdbcTemplate.update(
                "update user_balances set balance = balance - 1000 where user_id = 1"))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("chk_user_balances_non_negative");
    }
}
