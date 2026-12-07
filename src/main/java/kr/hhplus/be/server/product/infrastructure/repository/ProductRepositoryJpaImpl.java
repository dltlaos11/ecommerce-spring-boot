package kr.hhplus.be.server.product.infrastructure.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import jakarta.persistence.EntityManager;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class ProductRepositoryJpaImpl implements ProductRepository {

    private final ProductJpaRepository jpaRepository;

    private final EntityManager entityManager;

    @Override
    public Optional<Product> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public List<Product> findAll() {
        return jpaRepository.findAll();
    }

    @Override
    public List<Product> findAllById(List<Long> ids) {
        return jpaRepository.findAllById(ids);
    }

    @Override
    public Product save(Product product) {
        return jpaRepository.save(product);
    }

    @Override
    public void delete(Product product) {
        jpaRepository.delete(product);
    }

    @Override
    public void deleteById(Long id) {
        jpaRepository.deleteById(id);
        log.debug("🗑️ 상품 삭제: id = {}", id);
    }

    @Override
    public boolean decreaseStock(Long productId, int quantity) {
        int updated = jpaRepository.decreaseStock(productId, quantity, LocalDateTime.now());
        if (updated == 0) {
            return false;
        }

        // 벌크 UPDATE는 영속성 컨텍스트를 거치지 않는다. 같은 트랜잭션에서 이 상품을 이미 읽어 뒀다면
        // 그 엔티티는 차감 전 재고를 들고 있으므로 DB 값으로 다시 맞춘다.
        // (주문 흐름은 차감 전에 재고를 검증하며 엔티티를 읽고, 차감 후 다시 조회해 캐시에 넣는다.
        //  맞추지 않으면 차감 전 재고가 Redis 캐시에 저장된다)
        Product product = entityManager.find(Product.class, productId);
        if (product != null) {
            entityManager.refresh(product);
        }
        return true;
    }

    @Override
    public List<Product> findByNameContaining(String name) {
        return jpaRepository.findByNameContainingIgnoreCase(name);
    }

    @Override
    public List<Product> findByPriceBetween(BigDecimal minPrice, BigDecimal maxPrice) {
        return jpaRepository.findByPriceBetween(minPrice, maxPrice);
    }

    @Override
    public List<Product> findByStockQuantityGreaterThan(Integer quantity) {
        return jpaRepository.findByStockQuantityGreaterThan(quantity);
    }
}