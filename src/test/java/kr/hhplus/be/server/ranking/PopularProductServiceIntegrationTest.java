package kr.hhplus.be.server.ranking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.ranking.dto.PopularProductResponse;
import kr.hhplus.be.server.ranking.service.PopularProductService;

/**
 * 기간별 인기 상품 집계 (실제 MySQL의 GROUP BY 쿼리)
 *
 * 과거 구현은 주문 항목 전체를 읽어 자바에서 걸렀기 때문에 목(mock)으로 findAll만 흉내 내도 테스트가 됐다.
 * 이제 집계가 쿼리에 있으므로 실제 DB로 검증한다. created_at을 과거로 넣으려고 JdbcTemplate으로 직접 적재한다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class PopularProductServiceIntegrationTest {

    @Autowired
    private PopularProductService popularProductService;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update("DELETE FROM order_items");
    }

    @Test
    @DisplayName("기간 내 판매 수량 합계로 순위를 매기고, 수량·금액을 합산한다")
    void 기간_내_판매량으로_순위를_매기고_합산한다() {
        LocalDateTime now = LocalDateTime.now();
        insert(1L, "노트북", 1_000, 2, now.minusDays(1));
        insert(1L, "노트북", 1_000, 3, now.minusDays(2));   // 노트북 합계 5개, 5,000원
        insert(2L, "마우스", 100, 7, now.minusHours(3));    // 마우스 7개, 700원
        insert(3L, "키보드", 500, 1, now.minusDays(5));     // 키보드 1개

        List<PopularProductResponse> result = popularProductService.getPopularProducts(10, 7);

        assertThat(result).extracting(PopularProductResponse::productId).containsExactly(2L, 1L, 3L);
        assertThat(result).extracting(PopularProductResponse::rank).containsExactly(1, 2, 3);
        PopularProductResponse laptop = result.get(1);
        assertThat(laptop.productName()).isEqualTo("노트북");
        assertThat(laptop.totalSalesQuantity()).isEqualTo(5);
        assertThat(laptop.totalSalesAmount()).isEqualByComparingTo(BigDecimal.valueOf(5_000));
    }

    @Test
    @DisplayName("기간 밖의 주문은 집계하지 않는다")
    void 기간_밖_주문은_제외한다() {
        LocalDateTime now = LocalDateTime.now();
        insert(1L, "노트북", 1_000, 100, now.minusDays(40)); // 30일 전보다 오래됨
        insert(2L, "마우스", 100, 1, now.minusDays(1));

        List<PopularProductResponse> result = popularProductService.getPopularProducts(10, 30);

        assertThat(result).extracting(PopularProductResponse::productId).containsExactly(2L);
    }

    @Test
    @DisplayName("요청한 개수만큼만 돌려주고, 판매량이 같으면 상품 ID 순이다")
    void 개수를_제한하고_동률은_상품ID_순이다() {
        LocalDateTime now = LocalDateTime.now();
        insert(3L, "C", 100, 5, now);
        insert(1L, "A", 100, 5, now);
        insert(2L, "B", 100, 5, now);

        List<PopularProductResponse> result = popularProductService.getPopularProducts(2, 7);

        assertThat(result).extracting(PopularProductResponse::productId).containsExactly(1L, 2L);
    }

    @Test
    @DisplayName("기간 내 주문이 없으면 빈 목록이다")
    void 주문이_없으면_빈_목록이다() {
        assertThat(popularProductService.getPopularProducts(5, 30)).isEmpty();
    }

    private void insert(Long productId, String name, int price, int quantity, LocalDateTime createdAt) {
        jdbcTemplate.update("""
                INSERT INTO order_items (order_id, product_id, product_name, product_price, quantity, subtotal, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, 1L, productId, name, price, quantity, (long) price * quantity, createdAt);
    }
}
