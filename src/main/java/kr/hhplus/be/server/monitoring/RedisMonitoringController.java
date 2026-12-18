package kr.hhplus.be.server.monitoring;

import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.RedisClusterNode;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Redis 모니터링 컨트롤러
 * Redis Insight와 함께 사용하여 실시간 모니터링
 */
@RestController
@RequestMapping("/api/monitoring/redis")
@RequiredArgsConstructor
@Tag(name = "Redis 모니터링", description = """
        검증·디버깅용 Redis 상태 조회 API. 운영 노출은 권장하지 않습니다.

        조회 전용입니다. 과거에는 더미 키 생성(test-data)·정리(cleanup) API가 GET으로 있었는데, 더미 키가 실제 상품 캐시 키
        (products::1~5)와 같아 한 번 호출하면 상품 조회가 TTL 동안 500이 됐다(실측: ClassCastException). 실제 데이터로 확인할 수 있어 제거했다.
        경로에 버전(v1)을 두지 않습니다: 클라이언트용 API가 아니라 운영·검증 도구라 버전 정책 밖에 둡니다.
        키 조회는 `KEYS` 대신 `SCAN`으로 나눠 순회합니다. 그래도 전체 키를 훑는 일이라 운영에서 자주 호출하지 마세요.
        """)
public class RedisMonitoringController {

    @Qualifier("cacheRedisTemplate")
    private final RedisTemplate<String, Object> cacheRedisTemplate;

    /**
     * 현재 활성 락 상태 조회
     */
    @GetMapping("/locks")
    @Operation(summary = "활성 분산락 조회", description = """
            현재 잡혀 있는 Redisson 분산락을 조회합니다.

            락 키 형식: `ecommerce:{도메인}:{액션}:{식별자}`
            - `ecommerce:coupon:issue:{couponId}`
            - `ecommerce:user:{userId}` (충전·주문이 함께 잡음)
            - `ecommerce:product:{productId}` (주문 시 상품마다 하나씩)

            락은 수십~수백 ms만 유지되므로 평상시에는 비어 있는 것이 정상입니다.
            동시 요청을 발생시킨 상태에서 호출해야 관찰됩니다.
            """)
    public Map<String, Object> getActiveLocks() {
        // Redisson 락 키는 ecommerce:coupon:issue:*, ecommerce:user:*, ecommerce:product:* 형식이다 (LockKeys).
        // 과거 "ecommerce:lock:*"로 스캔해 실제 락이 하나도 잡히지 않았다.
        Set<String> lockKeys = scanKeys("ecommerce:*");
        
        Map<String, Object> result = new HashMap<>();
        Map<String, Object> locks = new HashMap<>();
        
        if (lockKeys != null) {
            for (String key : lockKeys) {
                String value = (String) cacheRedisTemplate.opsForValue().get(key);
                Long ttl = cacheRedisTemplate.getExpire(key);
                
                locks.put(key, Map.of(
                    "value", value != null ? value : "null",
                    "ttl", ttl,
                    "isActive", value != null && ttl > 0
                ));
            }
        }
        
        result.put("activeLockCount", locks.size());
        result.put("locks", locks);
        result.put("timestamp", LocalDateTime.now());
        
        return result;
    }

    /**
     * 현재 캐시 상태 조회
     */
    @GetMapping("/cache")
    @Operation(summary = "캐시 키 현황 조회", description = """
            Spring Cache가 적재한 캐시 키 개수를 반환합니다.

            - `products::{id}` — 상품 상세 캐시 (`@Cacheable(value = "products")`)

            상품 상세를 한 번도 조회하지 않았다면 0입니다. `GET /api/v1/products/{id}` 호출 후 확인하세요.
            """)
    public Map<String, Object> getCacheStatus() {
        Map<String, Object> result = new HashMap<>();
        
        // 상품 캐시 통계
        Set<String> productCacheKeys = scanKeys("products::*");
        result.put("productCacheCount", productCacheKeys != null ? productCacheKeys.size() : 0);
        result.put("timestamp", LocalDateTime.now());
        
        return result;
    }

    /**
     * Redis 키 패턴별 통계
     */
    @GetMapping("/stats")
    @Operation(summary = "키 패턴별 통계", description = """
            주요 키 패턴별 개수를 한 번에 반환합니다. 어떤 기능이 Redis를 쓰고 있는지 파악하는 용도입니다.

            캐시(`products::*`), 락(`ecommerce:*`), 쿠폰(`coupon:*`), 랭킹(`ranking:*`), 데이터 플랫폼 전송 기록(`dataplatform:sent:*`)
            """)
    public Map<String, Object> getRedisStats() {
        Map<String, Object> result = new HashMap<>();
        
        // 패턴별 키 개수 조회
        Map<String, Integer> keyPatterns = new HashMap<>();
        
        // 실제로 앱이 사용하는 키 패턴 (과거 존재하지 않는 패턴을 스캔해 항상 0이 나왔다)
        String[] patterns = {
            "products::*", // 상품 상세 캐시
            "coupon:stock:*", // 비동기 쿠폰 재고
            "coupon:issued:*", // 비동기 쿠폰 중복방지 Set
            "coupon:request:*", // 비동기 발급 요청 상태
            "ranking:{product}:*", // 상품 랭킹 ZSet
            "ecommerce:*", // 분산락
            "dataplatform:sent:*" // 데이터 플랫폼 전송 기록 (멱등성)
        };
        
        for (String pattern : patterns) {
            Set<String> keys = scanKeys(pattern);
            keyPatterns.put(pattern, keys != null ? keys.size() : 0);
        }
        
        result.put("keyPatterns", keyPatterns);
        result.put("timestamp", LocalDateTime.now());
        
        return result;
    }

    /**
     * 패턴에 맞는 키를 SCAN으로 모은다 (클러스터면 마스터 노드마다)
     *
     * 과거에는 KEYS를 썼다. Redis는 명령을 한 번에 하나씩 처리하므로, KEYS가 키 전체를 훑는 동안 다른 요청
     * (락·캐시·선착순)이 모두 멈춘다. SCAN은 커서로 조금씩 나눠 훑어 그 사이에 다른 명령이 끼어들 수 있다.
     * 클러스터에서는 키가 노드마다 흩어져 있어 노드별로 SCAN해야 한다 (레플리카는 마스터와 같은 키라 제외).
     */
    private Set<String> scanKeys(String pattern) {
        ScanOptions options = ScanOptions.scanOptions().match(pattern).count(1000).build();
        Set<String> keys = new HashSet<>();
        RedisConnectionFactory factory = cacheRedisTemplate.getRequiredConnectionFactory();

        if (factory instanceof LettuceConnectionFactory lettuce && lettuce.isClusterAware()) {
            try (RedisClusterConnection cluster = factory.getClusterConnection()) {
                for (RedisClusterNode master : cluster.clusterGetMasterReplicaMap().keySet()) {
                    try (Cursor<byte[]> cursor = cluster.scan(master, options)) {
                        cursor.forEachRemaining(key -> keys.add(new String(key, StandardCharsets.UTF_8)));
                    }
                }
            }
            return keys;
        }

        try (RedisConnection connection = factory.getConnection();
                Cursor<byte[]> cursor = connection.keyCommands().scan(options)) {
            cursor.forEachRemaining(key -> keys.add(new String(key, StandardCharsets.UTF_8)));
        }
        return keys;
    }
}
