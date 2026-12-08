package kr.hhplus.be.server.integration;

import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.product.cache.ProductCacheService;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;
import kr.hhplus.be.server.product.service.ProductService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 캐시 통합 테스트
 * - Redis TestContainers 사용
 * - Cache-Aside Pattern 검증
 * - TTL 및 무효화 검증
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
// 테스트 전체를 트랜잭션으로 감싸지 않는다. 캐시 매니저가 transactionAware라 트랜잭션 안의 캐시 저장·삭제는
// 커밋 후에 일어나는데, 테스트 트랜잭션은 끝에 롤백되므로 캐시가 영영 보이지 않는다(운영의 조회와도 다른 조건).
class CacheIntegrationTest {

    @Autowired
    private ProductService productService;
    
    @Autowired
    private ProductCacheService productCacheService;
    
    @Autowired
    private ProductRepository productRepository;
    
    @Autowired
    @Qualifier("cacheRedisTemplate")
    private RedisTemplate<String, Object> cacheRedisTemplate;

    private Product testProduct;

    @BeforeEach
    void setUp() {
        // Redis 캐시 초기화
        cacheRedisTemplate.getConnectionFactory().getConnection().flushAll();
        
        // 테스트 상품 생성
        testProduct = productRepository.save(
                new Product("캐시 테스트 상품", BigDecimal.valueOf(20000), 50));
    }

    @Test
    @DisplayName("상품 조회 시 캐시 적용 확인")
    void 상품_조회시_캐시_적용_확인() {
        // Given
        Long productId = testProduct.getId();
        String cacheKey = "products::" + productId; // Spring Cache 키 패턴

        // When - 첫 번째 조회 (캐시 미스, ProductCacheService 직접 호출)
        var cached1 = productCacheService.findProductById(productId);
        
        // Then - 캐시에 저장되었는지 확인
        assertThat(cacheRedisTemplate.hasKey(cacheKey)).isTrue();
        
        // When - 두 번째 조회 (캐시 히트)
        var cached2 = productCacheService.findProductById(productId);
        
        // Then - 동일한 결과 반환
        assertThat(cached1).isPresent();
        assertThat(cached2).isPresent();
        assertThat(cached1.get().getId()).isEqualTo(cached2.get().getId());
        assertThat(cached1.get().getName()).isEqualTo(cached2.get().getName());
    }

    @Test
    @DisplayName("재고 변경 시 캐시 무효화 확인")
    void 재고_변경시_캐시_무효화_확인() {
        // Given
        Long productId = testProduct.getId();
        
        // 캐시에 상품 정보 저장 (ProductCacheService 사용)
        productCacheService.findProductById(productId);
        String cacheKey = "products::" + productId; // Spring Cache 키 패턴
        assertThat(cacheRedisTemplate.hasKey(cacheKey)).isTrue();
        
        // When - 캐시 무효화 (재고 변경 시뮬레이션)
        productCacheService.evictProductCache(productId);
        
        // Then - 캐시가 무효화되었는지 확인
        assertThat(cacheRedisTemplate.hasKey(cacheKey)).isFalse();
    }
}