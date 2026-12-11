package kr.hhplus.be.server.config.redis;

import java.util.Collection;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;

import lombok.extern.slf4j.Slf4j;

/**
 * 캐시 저장소(Redis) 장애를 "캐시 없음"으로 흡수하는 CacheManager 래퍼
 *
 * 캐시는 성능 장치다. Redis가 죽었다고 DB가 멀쩡한 조회까지 실패하면 안 된다.
 * 과거에는 장애 시 상품 조회가 RedisConnectionFailureException으로 실패했고, 재고 변경 트랜잭션은
 * 캐시 삭제 실패 때문에 롤백됐다 (RedisOutageIntegrationTest로 재현).
 *
 * Spring의 CacheErrorHandler 대신 캐시 자체를 감싼 이유: CacheErrorHandler는 @Cacheable/@CacheEvict 경로만 처리한다.
 * 캐시 매니저가 transactionAware라 캐시 삭제는 커밋 후 콜백에서 실행되는데, 그 경로의 예외는 CacheErrorHandler를
 * 거치지 않고 커밋을 호출한 쪽으로 올라간다(이미 커밋된 쓰기가 실패 응답이 된다). 감싸는 순서:
 * TransactionAware(FailSafe(RedisCache)) → 커밋 후 삭제도 여기서 흡수된다.
 *
 * 분산락(Redisson)과 쿠폰 선착순 판정은 이 래퍼를 쓰지 않는다. 그쪽은 Redis 없이 진행하면 정합성이 깨지므로
 * 빠르게 실패하는 게 맞다.
 */
@Slf4j
public class FailSafeCacheManager implements CacheManager {

    private final CacheManager delegate;
    private final ConcurrentMap<String, Cache> caches = new ConcurrentHashMap<>();

    public FailSafeCacheManager(CacheManager delegate) {
        this.delegate = delegate;
    }

    @Override
    public Cache getCache(String name) {
        return caches.computeIfAbsent(name, key -> {
            Cache cache = delegate.getCache(key);
            return cache == null ? null : new FailSafeCache(cache);
        });
    }

    @Override
    public Collection<String> getCacheNames() {
        return delegate.getCacheNames();
    }

    static class FailSafeCache implements Cache {

        private final Cache delegate;

        FailSafeCache(Cache delegate) {
            this.delegate = delegate;
        }

        @Override
        public String getName() {
            return delegate.getName();
        }

        @Override
        public Object getNativeCache() {
            return delegate.getNativeCache();
        }

        /** 읽기 실패 = 캐시 미스. 호출 측(@Cacheable)이 DB에서 읽는다. */
        @Override
        public ValueWrapper get(Object key) {
            try {
                return delegate.get(key);
            } catch (RuntimeException e) {
                warn("get", key, e);
                return null;
            }
        }

        @Override
        public <T> T get(Object key, Class<T> type) {
            try {
                return delegate.get(key, type);
            } catch (RuntimeException e) {
                warn("get", key, e);
                return null;
            }
        }

        /** 캐시를 못 쓰면 원본(DB)에서 직접 읽는다. */
        @Override
        public <T> T get(Object key, Callable<T> valueLoader) {
            try {
                return delegate.get(key, valueLoader);
            } catch (Cache.ValueRetrievalException e) {
                throw e; // 원본 조회 자체의 실패는 캐시 장애가 아니다
            } catch (RuntimeException e) {
                warn("get", key, e);
                try {
                    return valueLoader.call();
                } catch (Exception loadFailure) {
                    throw new Cache.ValueRetrievalException(key, valueLoader, loadFailure);
                }
            }
        }

        @Override
        public void put(Object key, Object value) {
            try {
                delegate.put(key, value);
            } catch (RuntimeException e) {
                warn("put", key, e);
            }
        }

        /** 삭제 실패는 로그만 남긴다. 남은 값은 TTL로 정리된다. */
        @Override
        public void evict(Object key) {
            try {
                delegate.evict(key);
            } catch (RuntimeException e) {
                warn("evict", key, e);
            }
        }

        @Override
        public void clear() {
            try {
                delegate.clear();
            } catch (RuntimeException e) {
                warn("clear", "*", e);
            }
        }

        private void warn(String operation, Object key, RuntimeException e) {
            log.warn("캐시 {} 실패, 캐시 없이 진행: cache={}, key={}, cause={}",
                    operation, delegate.getName(), key, e.getMessage());
        }
    }
}
