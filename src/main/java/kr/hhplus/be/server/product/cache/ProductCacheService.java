package kr.hhplus.be.server.product.cache;

import java.util.Optional;

import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;

import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 상품 캐시 서비스 - Look-Aside(Cache-Aside)
 *
 * 캐시 키: products::{productId}, TTL은 CacheRedisConfig 기본값.
 * 캐시 매니저가 transactionAware라 트랜잭션 안의 저장·삭제는 커밋 후에 일어나고,
 * Redis 장애는 FailSafeCacheManager가 "캐시 없음"으로 흡수한다.
 *
 * 과거에는 쓰이지 않는 기능이 함께 있었다: 인기 상품 캐시(popular-products, 호출처 없음), 수동 캐시 저장과 TTL 랜덤화,
 * 캐시 스탬피드 방지 조회, 전체 캐시 삭제. 모두 호출하는 곳이 없어 제거했다.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class ProductCacheService {

    private final ProductRepository productRepository;

    @Cacheable(value = "products", key = "#productId")
    public Optional<Product> findProductById(Long productId) {
        log.debug("캐시 미스 - DB에서 상품 조회: productId={}", productId);
        return productRepository.findById(productId);
    }

    /**
     * 재고 등 상품 정보가 바뀌면 캐시를 지운다 (커밋 후 실행).
     */
    @CacheEvict(value = "products", key = "#productId")
    public void evictProductCache(Long productId) {
        log.debug("상품 캐시 무효화: productId={}", productId);
    }
}
