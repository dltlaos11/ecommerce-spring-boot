package kr.hhplus.be.server.config;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * TestContainers 설정 클래스
 * - MySQL: 데이터베이스
 * - Redis: 단일 인스턴스 (테스트 환경 단순화)
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

    @Bean
    @ServiceConnection
    MySQLContainer<?> mysqlContainer() {
        return new MySQLContainer<>(DockerImageName.parse("mysql:8.0"))
                .withDatabaseName("hhplus")
                .withUsername("test")
                .withPassword("test")
                .withReuse(true);
    }

    @Bean
    @ServiceConnection("redis")
    GenericContainer<?> redisContainer() {
        return new GenericContainer<>(DockerImageName.parse("redis:7.2.4-alpine"))
                .withExposedPorts(6379)
                .withCommand("redis-server --appendonly no")
                .withReuse(true);
    }

    /**
     * Redisson(분산락)용 프로퍼티 동적 등록
     *
     * @ServiceConnection은 Spring Data Redis에만 컨테이너 주소를 주입한다.
     * RedissonConfig는 app.redis.* 프로퍼티를 직접 읽으므로,
     * 컨테이너의 실제 host/port를 여기서 등록해줘야 localhost:6379로 빠지지 않는다.
     */
    @Bean
    DynamicPropertyRegistrar redissonProperties(GenericContainer<?> redisContainer) {
        return registry -> {
            registry.add("app.redis.host", redisContainer::getHost);
            registry.add("app.redis.port", () -> redisContainer.getMappedPort(6379));
            registry.add("spring.data.redis.host", redisContainer::getHost);
            registry.add("spring.data.redis.port", () -> redisContainer.getMappedPort(6379));
        };
    }
}