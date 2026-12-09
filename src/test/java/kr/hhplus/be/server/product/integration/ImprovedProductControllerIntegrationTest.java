package kr.hhplus.be.server.product.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.common.test.IntegrationTestBase;
import kr.hhplus.be.server.product.controller.ProductController.StockCheckResponse;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.product.repository.ProductRepository;
import kr.hhplus.be.server.ranking.dto.PopularProductResponse;

/**
 * 상품 API 통합 테스트
 *
 * 검증은 API 응답 본문으로 한다. 저장소를 다시 조회해 확인하면 API가 엉뚱한 값을 돌려줘도 통과한다.
 * 같은 DB를 다른 테스트와 함께 쓰므로 목록은 "개수"가 아니라 "이 테스트가 만든 상품이 들어 있는지/빠져 있는지"로 본다.
 */
@DisplayName("상품 API 통합 테스트")
class ImprovedProductControllerIntegrationTest extends IntegrationTestBase {

    private static final ParameterizedTypeReference<CommonResponse<List<ProductResponse>>> PRODUCT_LIST =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<ProductResponse>> PRODUCT =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<StockCheckResponse>> STOCK_CHECK =
            new ParameterizedTypeReference<>() {};
    private static final ParameterizedTypeReference<CommonResponse<List<PopularProductResponse>>> POPULAR_LIST =
            new ParameterizedTypeReference<>() {};

    @Autowired
    private ProductRepository productRepository;

    private final List<Long> createdProductIds = new ArrayList<>();

    @AfterEach
    void tearDown() {
        createdProductIds.forEach(id -> productRepository.findById(id).ifPresent(productRepository::delete));
        createdProductIds.clear();
    }

    @Test
    @DisplayName("사용자가 현재 판매 중인 모든 상품을 볼 수 있다")
    void 사용자가_현재_판매_중인_모든_상품을_볼_수_있다() {
        Product saved = save(generateUniqueProductName("통합테스트상품"), "100000", 10);

        List<ProductResponse> products = getData("/api/v1/products", PRODUCT_LIST);

        assertThat(products)
                .filteredOn(p -> p.id().equals(saved.getId()))
                .singleElement()
                .satisfies(p -> {
                    assertThat(p.name()).isEqualTo(saved.getName());
                    assertThat(p.price()).isEqualByComparingTo("100000");
                    assertThat(p.stockQuantity()).isEqualTo(10);
                });
    }

    @Test
    @DisplayName("사용자가 관심 있는 상품의 상세 정보를 볼 수 있다")
    void 사용자가_관심_있는_상품의_상세_정보를_볼_수_있다() {
        Product saved = save(generateUniqueProductName("특정조회테스트상품"), "150000", 5);

        ProductResponse product = getData("/api/v1/products/" + saved.getId(), PRODUCT);

        assertThat(product.id()).isEqualTo(saved.getId());
        assertThat(product.name()).isEqualTo(saved.getName());
        assertThat(product.price()).isEqualByComparingTo("150000");
        assertThat(product.stockQuantity()).isEqualTo(5);
    }

    @Test
    @DisplayName("존재하지 않는 상품을 조회하려고 하면 실패한다")
    void 존재하지_않는_상품을_조회하려고_하면_실패한다() {
        ResponseEntity<CommonResponse<ProductResponse>> response = get("/api/v1/products/999999999", PRODUCT);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(response.getBody().isSuccess()).isFalse();
        assertThat(response.getBody().getError().getCode()).isEqualTo("PRODUCT_NOT_FOUND");
    }

    @Test
    @DisplayName("사용자가 원하는 상품명으로 검색하여 찾을 수 있다")
    void 사용자가_원하는_상품명으로_검색하여_찾을_수_있다() {
        String keyword = "SEARCH_" + System.currentTimeMillis();
        Product laptop = save(keyword + "_노트북", "1000000", 5);
        Product keyboard = save(keyword + "_키보드", "100000", 10);
        save("일반마우스_" + System.currentTimeMillis(), "50000", 15);

        List<ProductResponse> products = getData("/api/v1/products?name=" + keyword, PRODUCT_LIST);

        assertThat(products).extracting(ProductResponse::id)
                .containsExactlyInAnyOrder(laptop.getId(), keyboard.getId());
    }

    @Test
    @DisplayName("사용자가 상품을 주문하기 전에 충분한 재고가 있는지 확인할 수 있다")
    void 사용자가_상품을_주문하기_전에_충분한_재고가_있는지_확인할_수_있다() {
        Product saved = save(generateUniqueProductName("재고확인상품"), "75000", 8);

        StockCheckResponse stock = getData("/api/v1/products/" + saved.getId() + "/stock?quantity=5", STOCK_CHECK);

        assertThat(stock).isEqualTo(new StockCheckResponse(saved.getId(), 5, 8, true));
    }

    @Test
    @DisplayName("사용자가 상품의 재고가 부족한 상황을 미리 알 수 있다")
    void 사용자가_상품의_재고가_부족한_상황을_미리_알_수_있다() {
        Product saved = save(generateUniqueProductName("재고부족상품"), "50000", 3);

        // 재고 부족은 오류가 아니라 결과: 200과 함께 available=false
        StockCheckResponse stock = getData("/api/v1/products/" + saved.getId() + "/stock?quantity=5", STOCK_CHECK);

        assertThat(stock).isEqualTo(new StockCheckResponse(saved.getId(), 5, 3, false));
    }

    @Test
    @DisplayName("사용자가 바로 구매 가능한 재고 있는 상품만 보고 싶어 한다")
    void 사용자가_바로_구매_가능한_재고_있는_상품만_보고_싶어_한다() {
        String baseName = "STOCK_TEST_" + System.currentTimeMillis();
        Product available = save(baseName + "_재고있음", "100000", 5);
        Product outOfStock = save(baseName + "_재고없음", "200000", 0);

        List<ProductResponse> products = getData("/api/v1/products?onlyAvailable=true", PRODUCT_LIST);

        assertThat(products).extracting(ProductResponse::id)
                .contains(available.getId())
                .doesNotContain(outOfStock.getId());
        assertThat(products).allSatisfy(p -> assertThat(p.stockQuantity()).isPositive());
    }

    @Test
    @DisplayName("주문이 없는 상품은 인기 상품에 나오지 않는다")
    void 주문이_없는_상품은_인기_상품에_나오지_않는다() {
        Product saved = save(generateUniqueProductName("인기상품테스트"), "200000", 10);

        List<PopularProductResponse> popular = getData("/api/v1/products/popular?limit=5&days=30", POPULAR_LIST);

        assertThat(popular).hasSizeLessThanOrEqualTo(5);
        assertThat(popular).extracting(PopularProductResponse::productId).doesNotContain(saved.getId());
    }

    @Test
    @DisplayName("잘못된 요청으로 상품을 조회하려고 하면 실패한다")
    void 잘못된_요청으로_상품을_조회하려고_하면_실패한다() {
        ResponseEntity<CommonResponse<List<PopularProductResponse>>> response =
                get("/api/v1/products/popular?limit=-1&days=500", POPULAR_LIST);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(response.getBody().isSuccess()).isFalse();
        assertThat(response.getBody().getError().getCode()).isEqualTo("INVALID_PARAMETER");
    }

    private Product save(String name, String price, int stock) {
        Product saved = productRepository.save(new Product(name, new BigDecimal(price), stock));
        createdProductIds.add(saved.getId());
        return saved;
    }

    private <T> ResponseEntity<CommonResponse<T>> get(String url, ParameterizedTypeReference<CommonResponse<T>> type) {
        return restTemplate.exchange(url, HttpMethod.GET, null, type);
    }

    private <T> T getData(String url, ParameterizedTypeReference<CommonResponse<T>> type) {
        ResponseEntity<CommonResponse<T>> response = get(url, type);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().isSuccess()).isTrue();
        return response.getBody().getData();
    }
}
