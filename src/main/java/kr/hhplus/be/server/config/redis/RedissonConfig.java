package kr.hhplus.be.server.config.redis;

import org.redisson.config.ClusterServersConfig;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import lombok.RequiredArgsConstructor;

/**
 * 분산락용 Redisson 설정
 * - 검증된 분산락 구현 (Redlock 알고리즘)
 * - Pub/Sub 기반 효율적인 대기
 * - 자동 재시도 및 공정성 보장
 * - 다양한 락 타입 지원 (공정락, 읽기/쓰기 락)
 * - 락용은 더 많은 커넥션 필요 (경합 상황 대응)
 */
@Configuration
@RequiredArgsConstructor
public class RedissonConfig {

    private final RedisProperties redisProperties;

    // Redis가 응답하지 않을 때 락 요청이 빨리 실패하게 한다.
    // 과거(타임아웃 3초, 재시도 3회, 간격 1.5초, 연결 10초)에는 Redis 장애 중 주문 하나가 락 획득 실패까지 34초 걸렸다
    // (RedisOutageIntegrationTest). 그동안 Tomcat 스레드가 묶여, 장애가 길어지면 Redis와 무관한 API까지 응답을 못 한다.
    // 정상 상태의 Redis 명령은 수 ms라 1초는 충분히 넉넉하다.
    private static final int LOCK_COMMAND_TIMEOUT_MS = 1000;
    private static final int LOCK_RETRY_ATTEMPTS = 1;
    private static final int LOCK_RETRY_INTERVAL_MS = 500;

    @Bean
    public RedissonClient redissonClient() {
        Config config = new Config();

        if (redisProperties.isClusterMode()) {
            // 클러스터 설정 - 락용은 16개 커넥션으로 경합 상황 대응
            String[] redisUrls = redisProperties.getClusterNodes().stream()
                    .map(node -> "redis://" + node)
                    .toArray(String[]::new);

            ClusterServersConfig clusterConfig = config.useClusterServers()
                    .addNodeAddress(redisUrls)
                    .setMasterConnectionPoolSize(16) // 마스터 커넥션 풀: 16개
                    .setSlaveConnectionPoolSize(16) // 슬레이브 커넥션 풀: 16개
                    .setMasterConnectionMinimumIdleSize(8) // 마스터 최소 유지: 8개
                    .setSlaveConnectionMinimumIdleSize(8) // 슬레이브 최소 유지: 8개
                    .setTimeout(LOCK_COMMAND_TIMEOUT_MS)
                    .setRetryAttempts(LOCK_RETRY_ATTEMPTS)
                    .setRetryInterval(LOCK_RETRY_INTERVAL_MS)
                    .setCheckSlotsCoverage(false); // 불완전한 클러스터에서도 작동

            // 로컬 개발용 주소 변환 (app.redis.nat-map, Lettuce와 같은 표를 씀).
            // 과거에는 이 표가 코드에 하드코딩돼 있어 운영 클러스터에도 적용됐다.
            if (!redisProperties.getNatMap().isEmpty()) {
                clusterConfig.setNatMap(redisProperties.getNatMap());
            }
        } else {
            // 단일 인스턴스 설정 (테스트 환경)
            config.useSingleServer()
                    .setAddress("redis://" + redisProperties.getHost() + ":" + redisProperties.getPort())
                    .setConnectionPoolSize(16) // 락용 커넥션 풀: 16개
                    .setConnectionMinimumIdleSize(8) // 최소 유지 커넥션: 8개
                    .setTimeout(LOCK_COMMAND_TIMEOUT_MS)
                    .setRetryAttempts(LOCK_RETRY_ATTEMPTS)
                    .setRetryInterval(LOCK_RETRY_INTERVAL_MS)
                    .setConnectTimeout(LOCK_COMMAND_TIMEOUT_MS);
        }

        return Redisson.create(config);
    }
}