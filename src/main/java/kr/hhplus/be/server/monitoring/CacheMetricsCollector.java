package kr.hhplus.be.server.monitoring;

import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.CacheManager;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 캐시 성능 메트릭 수집기
 * - 캐시 히트율 추적
 * - Redis 상태 모니터링
 * - 성능 지표 제공
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CacheMetricsCollector {

    @Qualifier("cacheRedisTemplate")
    private final RedisTemplate<String, Object> cacheRedisTemplate;

    private final CacheManager cacheManager;

    /**
     * KEYS 명령어 대신 SCAN 사용으로 성능 개선
     */
    public Set<String> scanKeys(String pattern) {
        Set<String> keys = new HashSet<>();
        ScanOptions options = ScanOptions.scanOptions().match(pattern).count(100).build();

        try (var cursor = cacheRedisTemplate.scan(options)) {
            cursor.forEachRemaining(keys::add);
        }

        return keys;
    }

    /**
     * 캐시 히트 기록
     */
    public void recordCacheHit(String cacheName) {
        String metricKey = "ecommerce:metrics:cache:hit:" + LocalDate.now();
        cacheRedisTemplate.opsForHash().increment(metricKey, cacheName, 1);
        cacheRedisTemplate.expire(metricKey, Duration.ofDays(7));
        log.debug("캐시 히트 기록: {}", cacheName);
    }

    /**
     * 캐시 미스 기록
     */
    public void recordCacheMiss(String cacheName) {
        String metricKey = "ecommerce:metrics:cache:miss:" + LocalDate.now();
        cacheRedisTemplate.opsForHash().increment(metricKey, cacheName, 1);
        cacheRedisTemplate.expire(metricKey, Duration.ofDays(7));
        log.debug("캐시 미스 기록: {}", cacheName);
    }

    /**
     * 캐시 메트릭 조회
     */
    public Map<String, Object> getCacheMetrics() {
        LocalDate today = LocalDate.now();
        String hitKey = "ecommerce:metrics:cache:hit:" + today;
        String missKey = "ecommerce:metrics:cache:miss:" + today;

        Map<Object, Object> hits = cacheRedisTemplate.opsForHash().entries(hitKey);
        Map<Object, Object> misses = cacheRedisTemplate.opsForHash().entries(missKey);

        Map<String, Double> hitRates = new HashMap<>();
        for (Object cache : hits.keySet()) {
            long hitCount = Long.parseLong(hits.get(cache).toString());
            long missCount = Long.parseLong(misses.getOrDefault(cache, "0").toString());

            if (hitCount + missCount > 0) {
                double hitRate = (double) hitCount / (hitCount + missCount) * 100;
                hitRates.put(cache.toString(), hitRate);
            }
        }

        return Map.of(
                "hitRates", hitRates,
                "totalHits", hits.values().stream().mapToLong(v -> Long.parseLong(v.toString())).sum(),
                "totalMisses", misses.values().stream().mapToLong(v -> Long.parseLong(v.toString())).sum(),
                "date", today.toString());
    }

    /**
     * Redis 상태 확인
     */
    public Map<String, Object> getRedisStatus() {
        Map<String, Object> status = new HashMap<>();

        try {
            // Redis 연결 상태 확인
            cacheRedisTemplate.opsForValue().set("health:check", "ok", Duration.ofSeconds(1));
            String result = (String) cacheRedisTemplate.opsForValue().get("health:check");
            status.put("connected", "ok".equals(result));

            // 활성 키 개수 (SCAN 사용으로 성능 개선)
            Set<String> productKeys = scanKeys("ecommerce::products::*");
            Set<String> popularKeys = scanKeys("ecommerce::popular-products::*");
            Set<String> lockKeys = scanKeys("ecommerce:lock:*");

            status.put("productCacheCount", productKeys.size());
            status.put("popularCacheCount", popularKeys.size());
            status.put("activeLockCount", lockKeys.size());

        } catch (Exception e) {
            status.put("connected", false);
            status.put("error", e.getMessage());
            log.error("Redis 상태 확인 실패", e);
        }

        return status;
    }
}

/**
 * 캐시 및 분산락 모니터링 API
 */
@RestController
@RequestMapping("/api/monitoring")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "캐시/락 모니터링", description = """
        캐시 히트율과 Redis 연결 상태를 조회하는 검증용 API.

        `RedisMonitoringController`(KEYS 사용)와 달리 **SCAN**으로 키를 훑기 때문에
        Redis를 블로킹하지 않습니다. 키가 많은 환경에서는 이쪽을 쓰세요.
        """)
class CacheMonitoringController {

    private final CacheMetricsCollector metricsCollector;

    @Qualifier("cacheRedisTemplate")
    private final RedisTemplate<String, Object> cacheRedisTemplate;

    @GetMapping("/cache/metrics")
    @Operation(summary = "캐시 히트율 조회", description = """
            오늘의 캐시 히트/미스 횟수와 히트율을 반환합니다.
            (`ecommerce:metrics:cache:hit:{날짜}`, `...:miss:{날짜}` 카운터 기준)

            같은 상품을 두 번 조회하면 두 번째가 히트로 잡혀야 정상입니다.
            """)
    public Map<String, Object> getCacheMetrics() {
        return metricsCollector.getCacheMetrics();
    }

    @GetMapping("/redis/status")
    @Operation(summary = "Redis 연결 상태 조회", description = """
            Redis 연결 가능 여부와 서버 정보를 반환합니다.
            앱이 어떤 Redis(단일/클러스터)에 붙어 있는지 확인할 때 유용합니다.
            """)
    public Map<String, Object> getRedisStatus() {
        return metricsCollector.getRedisStatus();
    }

    @GetMapping("/locks/status")
    @Operation(summary = "활성 분산락 조회 (SCAN)", description = """
            현재 잡혀 있는 분산락을 SCAN으로 조회합니다.

            락 키 형식: `ecommerce:coupon:issue:{couponId}`, `ecommerce:balance:charge:{userId}`,
            `ecommerce:product:{productId}` (주문 시 상품마다)

            락 유지 시간이 짧아 평상시엔 비어 있는 것이 정상입니다.
            """)
    public Map<String, Object> getLockStatus() {
        // 실제 락 키는 ecommerce:coupon:issue:* 등의 형식이라 "ecommerce:lock:*"으로는 잡히지 않는다.
        Set<String> lockKeys = metricsCollector.scanKeys("ecommerce:*");

        Map<String, Object> lockStatus = new HashMap<>();
        if (lockKeys != null) {
            for (String key : lockKeys) {
                String value = (String) cacheRedisTemplate.opsForValue().get(key);
                Long ttl = cacheRedisTemplate.getExpire(key);

                lockStatus.put(key, Map.of(
                        "value", value != null ? value : "null",
                        "ttl", ttl,
                        "isLocked", value != null));
            }
        }

        return Map.of(
                "activeLocks", lockStatus.size(),
                "locks", lockStatus,
                "timestamp", System.currentTimeMillis());
    }

    @GetMapping("/performance/summary")
    @Operation(summary = "성능 요약 (캐시+Redis+락)", description = """
            캐시 히트율, Redis 상태, 활성 락 개수를 한 번에 반환합니다.
            부하 테스트 중 주기적으로 호출해 추이를 보기 좋습니다.
            """)
    public Map<String, Object> getPerformanceSummary() {
        Map<String, Object> summary = new HashMap<>();

        // 캐시 메트릭
        Map<String, Object> cacheMetrics = metricsCollector.getCacheMetrics();
        summary.put("cache", cacheMetrics);

        // Redis 상태
        Map<String, Object> redisStatus = metricsCollector.getRedisStatus();
        summary.put("redis", redisStatus);

        // 활성 락 개수 (SCAN 사용)
        Set<String> lockKeys = metricsCollector.scanKeys("ecommerce:*");
        summary.put("activeLocks", lockKeys.size());

        return summary;
    }
}