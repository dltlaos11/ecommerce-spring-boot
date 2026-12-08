package kr.hhplus.be.server.monitoring;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Qualifier;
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
 * 캐시·락 상태 조회 (검증용)
 *
 * 과거에는 캐시 히트율을 Redis Hash(ecommerce:metrics:cache:*)로 집계하는 API가 있었지만, 그 Hash에 쓰는 코드가
 * 하나도 없어 항상 빈 값이었다. 오해를 만드는 지표라 제거했다. 히트율이 필요하면 Micrometer 캐시 지표를 쓴다.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class CacheMetricsCollector {

    @Qualifier("cacheRedisTemplate")
    private final RedisTemplate<String, Object> cacheRedisTemplate;

    // 분산락 키 접두사 (LockKeys: ecommerce:product:*, ecommerce:user:*, ecommerce:coupon:issue:*)
    static final String LOCK_KEY_PATTERN = "ecommerce:*";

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
     * Redis 상태 확인
     */
    public Map<String, Object> getRedisStatus() {
        Map<String, Object> status = new HashMap<>();

        try {
            // Redis 연결 상태 확인
            cacheRedisTemplate.opsForValue().set("health:check", "ok", Duration.ofSeconds(1));
            String result = (String) cacheRedisTemplate.opsForValue().get("health:check");
            status.put("connected", "ok".equals(result));

            // 활성 키 개수 (SCAN). 과거 패턴(ecommerce::products::*, ecommerce:lock:* 등)은 실제 키 형식과 달라
            // 항상 0이었다. 상품 캐시 키는 products::{id}, 락 키는 LockKeys 형식이다.
            status.put("productCacheCount", scanKeys("products::*").size());
            status.put("activeLockCount", scanKeys(LOCK_KEY_PATTERN).size());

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
        Redis 연결 상태, 상품 캐시 키 수, 활성 분산락을 조회하는 검증용 API.

        `RedisMonitoringController`(KEYS 사용)와 달리 **SCAN**으로 키를 훑기 때문에
        Redis를 블로킹하지 않습니다. 키가 많은 환경에서는 이쪽을 쓰세요.
        """)
class CacheMonitoringController {

    private final CacheMetricsCollector metricsCollector;

    @Qualifier("cacheRedisTemplate")
    private final RedisTemplate<String, Object> cacheRedisTemplate;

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

            락 키 형식: `ecommerce:coupon:issue:{couponId}`, `ecommerce:user:{userId}`,
            `ecommerce:product:{productId}` (주문 시 상품마다)

            락 유지 시간이 짧아 평상시엔 비어 있는 것이 정상입니다.
            """)
    public Map<String, Object> getLockStatus() {
        // 실제 락 키는 ecommerce:coupon:issue:* 등의 형식이라 "ecommerce:lock:*"으로는 잡히지 않는다.
        Set<String> lockKeys = metricsCollector.scanKeys(CacheMetricsCollector.LOCK_KEY_PATTERN);

        // Redisson 락은 Hash(소유 스레드 → 재진입 횟수)다. 과거에는 문자열로 GET해서, 락이 잡혀 있는 순간
        // 호출하면 WRONGTYPE 오류가 났다(락이 수 ms라 평소엔 드러나지 않음). 타입과 남은 시간만 보여 준다.
        Map<String, Object> lockStatus = new HashMap<>();
        for (String key : lockKeys) {
            lockStatus.put(key, Map.of(
                    "type", String.valueOf(cacheRedisTemplate.type(key)),
                    "ttlSeconds", cacheRedisTemplate.getExpire(key)));
        }

        return Map.of(
                "activeLocks", lockStatus.size(),
                "locks", lockStatus,
                "timestamp", System.currentTimeMillis());
    }
}
