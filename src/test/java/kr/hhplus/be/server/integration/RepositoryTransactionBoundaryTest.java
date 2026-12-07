package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;

/**
 * 트랜잭션 경계는 UseCase/Service에 있다
 *
 * 저장소 구현체는 트랜잭션을 선언하지 않는다. 과거에는 메서드마다 @Transactional이 있어서,
 * 호출 측이 트랜잭션을 빠뜨려도 원자적 차감이 혼자 커밋되며 조용히 "동작"했다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class RepositoryTransactionBoundaryTest {

    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    @DisplayName("원자적 재고 차감을 트랜잭션 밖에서 부르면 실패하고, 재고는 그대로다")
    void 트랜잭션_밖_원자적_차감은_실패한다() {
        Product product = productRepository.save(new Product("경계 상품", BigDecimal.valueOf(1_000), 10));

        assertThatThrownBy(() -> productRepository.decreaseStock(product.getId(), 1))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasMessageContaining("transaction");

        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(10);
    }

    @Test
    @DisplayName("트랜잭션 안에서는 원자적 재고 차감이 동작한다")
    void 트랜잭션_안_원자적_차감은_동작한다() {
        Product product = productRepository.save(new Product("경계 상품", BigDecimal.valueOf(1_000), 10));

        Boolean decreased = transactionTemplate.execute(status -> productRepository.decreaseStock(product.getId(), 3));

        assertThat(decreased).isTrue();
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(7);
    }
}
