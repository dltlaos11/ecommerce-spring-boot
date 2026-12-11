package kr.hhplus.be.server.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;

import lombok.extern.slf4j.Slf4j;

/**
 * 기동 시 DB·Redis 초기화 (local, loadtest 전용)
 *
 * 과거 ddl-auto=create-drop이 하던 "매 기동마다 빈 DB" 동작을 Flyway로 유지한다.
 * 차이는 스키마의 출처다. 이제 테이블·제약은 엔티티가 아니라 마이그레이션 스크립트가 만든다.
 *
 * Redis도 함께 비운다. 과거에는 DB만 비워서 이전 실행의 쿠폰 재고·발급 기록이 Redis에만 남았다
 * (실측: 재시작 두 번 뒤 쿠폰 발급 Set 4명, DB 발급 2건). 부하 테스트는 매번 같은 초기 상태에서 시작해야 비교할 수 있다.
 * 클러스터 연결의 flushDb는 모든 마스터 노드에 보내진다.
 *
 * app.db.reset-on-start=true일 때만 등록되며, 운영 설정에서는 켜지 않는다
 * (켜더라도 spring.flyway.clean-disabled 기본값 true가 clean을 막는다).
 */
@Slf4j
@Configuration
@ConditionalOnProperty(name = "app.db.reset-on-start", havingValue = "true")
public class FlywayResetConfig {

    @Bean
    public FlywayMigrationStrategy cleanThenMigrate(
            @Qualifier("cacheRedisConnectionFactory") ObjectProvider<RedisConnectionFactory> redisConnectionFactory) {
        return flyway -> {
            log.warn("app.db.reset-on-start=true: DB를 비우고 마이그레이션을 다시 적용합니다");
            flyway.clean();
            flyway.migrate();
            flushRedis(redisConnectionFactory.getIfAvailable());
        };
    }

    private void flushRedis(RedisConnectionFactory factory) {
        if (factory == null) {
            return;
        }
        // Redis가 꺼져 있어도 앱은 뜬다 (Redis 장애 중에도 캐시는 DB로 우회하는 것과 같은 원칙)
        try (RedisConnection connection = factory.getConnection()) {
            connection.serverCommands().flushDb();
            log.warn("app.db.reset-on-start=true: Redis도 비웠습니다");
        } catch (Exception e) {
            log.warn("app.db.reset-on-start=true: Redis를 비우지 못했습니다 (계속 기동): {}", e.getMessage());
        }
    }
}
