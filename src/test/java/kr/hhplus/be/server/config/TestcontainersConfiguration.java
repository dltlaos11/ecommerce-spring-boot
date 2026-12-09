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

    /**
     * Redis 컨테이너를 띄우고, 매핑된 포트에서 실제로 Redis가 응답하는지(PING → +PONG) 확인한다.
     *
     * 원인을 확정하지 못한 일시 실패가 두 번 있었다: Redisson이 Redis 포트로 연결했는데 HTTP 서버가 "400 Bad Request"로
     * 응답했다. 같은 포트 번호를 다른 프로세스(직전 테스트 JVM의 웹 서버로 추정)가 쥐고 있던 것으로 보인다.
     * Redis가 아닌 것이 응답하면 컨테이너를 내리고 새 포트로 다시 띄운다(최대 3번). 그래도 안 되면 원인이 보이게 실패한다.
     */
    @Bean
    @ServiceConnection("redis")
    GenericContainer<?> redisContainer() {
        for (int attempt = 1; attempt <= 3; attempt++) {
            GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7.2.4-alpine"))
                    .withExposedPorts(6379)
                    .withCommand("redis-server --appendonly no")
                    .withReuse(true);
            redis.start();
            String reply = ping(redis.getHost(), redis.getMappedPort(6379));
            if ("+PONG".equals(reply)) {
                return redis;
            }
            System.err.printf("Redis 포트 %d에서 Redis가 아닌 응답(%s) - 포트 충돌로 보고 컨테이너를 다시 띄웁니다 (%d/3)%n",
                    redis.getMappedPort(6379), reply, attempt);
            redis.stop();
        }
        throw new IllegalStateException("Redis 컨테이너의 매핑 포트에서 3번 연속 Redis가 아닌 서버가 응답했습니다 (포트 충돌)");
    }

    private static String ping(String host, int port) {
        try (java.net.Socket socket = new java.net.Socket()) {
            socket.connect(new java.net.InetSocketAddress(host, port), 2000);
            socket.setSoTimeout(2000);
            socket.getOutputStream().write("PING\r\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            String line = new java.io.BufferedReader(new java.io.InputStreamReader(
                    socket.getInputStream(), java.nio.charset.StandardCharsets.US_ASCII)).readLine();
            return line == null ? "(응답 없음)" : line;
        } catch (java.io.IOException e) {
            return "(연결 실패: " + e.getMessage() + ")";
        }
    }

    /**
     * Redisson(분산락)용 프로퍼티 동적 등록
     *
     * @ServiceConnection은 Spring Boot의 자동 Redis 설정에만 컨테이너 주소를 준다.
     * 이 프로젝트는 Lettuce·Redisson 연결을 모두 코드로 만들고 app.redis.*를 읽으므로,
     * 컨테이너의 실제 host/port를 여기서 등록해줘야 localhost:6379로 빠지지 않는다.
     */
    @Bean
    DynamicPropertyRegistrar redissonProperties(GenericContainer<?> redisContainer) {
        return registry -> {
            registry.add("app.redis.host", redisContainer::getHost);
            registry.add("app.redis.port", () -> redisContainer.getMappedPort(6379));
        };
    }
}