package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;
import kr.hhplus.be.server.product.service.ProductService;

/**
 * 상품 캐시 삭제는 커밋 후에 일어나야 한다
 *
 * 재고 차감 트랜잭션 안에서 캐시를 지우면, 커밋 전에 들어온 조회가 캐시를 못 찾고 DB에서
 * 아직 커밋되지 않은(= 차감 전) 재고를 읽어 다시 캐시에 넣는다. 커밋 뒤에도 캐시는 TTL 동안 틀린 값을 준다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class CacheEvictAfterCommitTest {

    @Autowired
    private ProductService productService;
    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    @DisplayName("재고 차감 트랜잭션이 커밋되기 전에 다른 요청이 조회해도, 커밋 후 캐시는 차감된 재고를 준다")
    void 커밋_전_조회가_끼어들어도_커밋_후_캐시는_최신이다() {
        Product product = productRepository.save(new Product("캐시 경계 상품", BigDecimal.valueOf(1_000), 10));
        Long productId = product.getId();
        productService.getProduct(productId); // 캐시 적재 (재고 10)

        transactionTemplate.executeWithoutResult(status -> {
            productService.reduceStock(productId, 1); // DB 9(미커밋), 캐시 삭제

            // 커밋 전에 다른 스레드(다른 요청)가 조회: 다른 트랜잭션이라 DB에서는 아직 10이 보인다
            CompletableFuture.runAsync(() -> productService.getProduct(productId)).join();
        });

        assertThat(productService.getProduct(productId).stockQuantity()).isEqualTo(9);
    }
}
