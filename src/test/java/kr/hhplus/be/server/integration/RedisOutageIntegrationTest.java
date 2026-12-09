package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.GenericContainer;

import kr.hhplus.be.server.balance.repository.UserBalanceRepository;
import kr.hhplus.be.server.common.lock.DistributedLockException;
import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.order.application.CreateOrderCommand;
import kr.hhplus.be.server.order.application.CreateOrderUseCase;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.order.repository.OrderRepository;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;
import kr.hhplus.be.server.product.service.ProductService;
import kr.hhplus.be.server.support.TestDataHelper;
import lombok.extern.slf4j.Slf4j;

/**
 * Redis 장애 시 동작 (실제 Redis 컨테이너를 일시정지)
 *
 * 일시정지는 "연결은 있는데 응답이 없는" 장애다. 클라이언트는 타임아웃까지 기다린다.
 *
 * 기대하는 동작:
 * - 캐시(상품 조회·캐시 삭제)는 Redis 없이도 DB로 동작한다 (캐시는 성능 장치일 뿐)
 * - 분산락이 필요한 쓰기(주문)는 빠르게 실패하고, DB에는 아무것도 남지 않는다 (락 없이 진행하면 동시성 보호가 사라짐)
 */
@Slf4j
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class RedisOutageIntegrationTest {

    @Autowired
    @Qualifier("redisContainer")
    private GenericContainer<?> redisContainer;
    @Autowired
    private ProductService productService;
    @Autowired
    private ProductRepository productRepository;
    @Autowired
    private CreateOrderUseCase createOrderUseCase;
    @Autowired
    private UserBalanceRepository userBalanceRepository;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private TestDataHelper testDataHelper;
    @Autowired
    @Qualifier("cacheRedisTemplate")
    private org.springframework.data.redis.core.RedisTemplate<String, Object> cacheRedisTemplate;

    private boolean paused;

    private void pauseRedis() {
        redisContainer.getDockerClient().pauseContainerCmd(redisContainer.getContainerId()).exec();
        paused = true;
    }

    @AfterEach
    void unpauseRedis() {
        if (paused) {
            redisContainer.getDockerClient().unpauseContainerCmd(redisContainer.getContainerId()).exec();
            paused = false;
        }
    }

    @Test
    @DisplayName("Redis가 응답하지 않아도 상품 조회는 DB에서 읽어 성공한다")
    void Redis_장애에도_상품_조회는_DB로_성공한다() {
        Product product = productRepository.save(new Product("장애 조회 상품", BigDecimal.valueOf(1_000), 10));
        pauseRedis();

        long start = System.currentTimeMillis();
        var response = productService.getProduct(product.getId());
        long elapsed = System.currentTimeMillis() - start;
        log.info("Redis 장애 중 상품 조회: {}ms, 재고 {}", elapsed, response.stockQuantity());

        assertThat(response.stockQuantity()).isEqualTo(10);
    }

    @Test
    @DisplayName("Redis가 응답하지 않아도 재고 변경 트랜잭션은 커밋된다 (캐시 삭제 실패가 쓰기를 되돌리면 안 된다)")
    void Redis_장애에도_재고_변경은_커밋된다() {
        Product product = productRepository.save(new Product("장애 쓰기 상품", BigDecimal.valueOf(1_000), 10));
        pauseRedis();

        long start = System.currentTimeMillis();
        transactionTemplate.executeWithoutResult(status -> productService.reduceStock(product.getId(), 1));
        long elapsed = System.currentTimeMillis() - start;
        log.info("Redis 장애 중 재고 변경: {}ms", elapsed);

        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(9);
    }

    @Test
    @DisplayName("Redis가 돌아오면 캐시가 다시 동작한다 (장애 중에는 캐시 없이, 복구 후에는 캐시에 저장)")
    void Redis_복구_후_캐시가_다시_동작한다() {
        Product product = productRepository.save(new Product("복구 상품", BigDecimal.valueOf(1_000), 10));
        String cacheKey = "products::" + product.getId();
        pauseRedis();
        productService.getProduct(product.getId()); // 장애 중: DB에서 읽고, 캐시 저장은 실패(흡수)

        unpauseRedis();
        productService.getProduct(product.getId()); // 복구 후: 캐시 미스 → DB → 캐시 저장

        assertThat(cacheRedisTemplate.hasKey(cacheKey)).isTrue();
    }

    @Test
    @DisplayName("Redis가 응답하지 않으면 주문은 분산락을 못 잡아 실패하고, DB에는 아무것도 남지 않는다")
    void Redis_장애_시_주문은_실패하고_DB는_그대로다() {
        long userId = 9801L;
        testDataHelper.createUserBalanceWithAmount(userId, BigDecimal.valueOf(100_000));
        Product product = testDataHelper.createTestProduct("장애 주문 상품", BigDecimal.valueOf(1_000), 10);
        pauseRedis();

        long start = System.currentTimeMillis();
        assertThatThrownBy(() -> createOrderUseCase.execute(new CreateOrderCommand(
                new CreateOrderRequest(userId, List.of(new OrderItemRequest(product.getId(), 1)), null))))
                // 응답 없음(tryLock 타임아웃)이든 연결 끊김(RedisException)이든 같은 예외(503)로 맞춘다
                .isInstanceOf(DistributedLockException.class)
                .satisfies(e -> log.info("Redis 장애 중 주문 실패: {}ms, {}",
                        System.currentTimeMillis() - start, e.getMessage()));

        // 락보다 먼저 일어나는 일은 없다: 재고·잔액·주문 모두 그대로
        assertThat(productRepository.findById(product.getId()).orElseThrow().getStockQuantity()).isEqualTo(10);
        assertThat(userBalanceRepository.findByUserId(userId).orElseThrow().getBalance())
                .isEqualByComparingTo("100000");
        assertThat(orderRepository.findByUserIdOrderByCreatedAtDesc(userId)).isEmpty();
    }
}
