package kr.hhplus.be.server.common.test;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.MySQLContainer;

import jakarta.persistence.EntityManager;
import kr.hhplus.be.server.config.TestcontainersConfiguration;

/**
 * HTTP 통합 테스트 기본 클래스 (실제 서버를 무작위 포트로 띄우고 TestRestTemplate으로 호출)
 *
 * 컨테이너(MySQL·Redis)는 TestcontainersConfiguration 하나가 띄운다.
 * 과거에는 이 클래스가 MySQL을 따로 하나 더 띄우고 연결 정보를 덮어써서, 테스트 클래스마다 MySQL이 2개씩 떴다.
 * 컨테이너가 많을수록 호스트 포트도 많이 쓰는데, 원인을 확정하지 못한 일시 실패(Redis 포트에 HTTP 서버가 응답)가
 * 이 클래스를 상속한 테스트에서만 두 번 나와 정리했다. 실패 시에는 포트 정보를 남긴다(logContainerStatus).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
public abstract class IntegrationTestBase {

    @Autowired
    protected TestRestTemplate restTemplate;

    @Autowired
    protected EntityManager entityManager;

    @Autowired
    private MySQLContainer<?> mysqlContainer;

    @Autowired
    @Qualifier("redisContainer")
    private GenericContainer<?> redisContainer;

    @LocalServerPort
    private int serverPort;

    @BeforeEach
    void setUp() {
        verifyTestEnvironment();
    }

    protected void verifyTestEnvironment() {
        if (!mysqlContainer.isRunning() || !redisContainer.isRunning()) {
            logContainerStatus();
            throw new IllegalStateException("테스트 컨테이너가 실행 중이 아닙니다.");
        }
    }

    protected Long generateUniqueUserId() {
        return System.currentTimeMillis() % 100000 + 1000;
    }

    protected String generateUniqueProductName(String baseName) {
        return baseName + "_" + System.currentTimeMillis();
    }

    /**
     * 테스트 트랜잭션 안에서 쓴 내용을 DB에 내보내고 1차 캐시를 비운다.
     *
     * 트랜잭션이 없으면(클래스에 @Transactional이 없는 테스트) 저장소의 save가 이미 각자 커밋했으므로 내보낼 것이 없다.
     * 과거 구현은 이 경우 flush의 TransactionRequiredException을 try/catch로 삼켜, 매번 실패하는데도 드러나지 않았다.
     */
    protected void flushAndClear() {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            entityManager.flush();
            entityManager.clear();
        }
    }

    /**
     * 컨테이너와 서버 포트를 남긴다. 포트가 겹치면 여기서 바로 보인다.
     */
    protected void logContainerStatus() {
        System.err.println("=== 테스트 환경 ===");
        System.err.println("서버 포트: " + serverPort);
        System.err.println("MySQL: running=" + mysqlContainer.isRunning()
                + ", " + (mysqlContainer.isRunning() ? mysqlContainer.getJdbcUrl() : "-"));
        System.err.println("Redis: running=" + redisContainer.isRunning()
                + ", " + (redisContainer.isRunning()
                        ? redisContainer.getHost() + ":" + redisContainer.getMappedPort(6379) : "-"));
    }

    protected void debugTestFailure(String testName, Exception e) {
        System.err.println("테스트 실패: " + testName + " - " + e.getClass().getSimpleName() + ": " + e.getMessage());
        logContainerStatus();
    }
}
