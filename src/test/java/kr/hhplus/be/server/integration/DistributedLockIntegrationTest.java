package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import kr.hhplus.be.server.balance.application.ChargeBalanceCommand;
import kr.hhplus.be.server.balance.application.ChargeBalanceUseCase;
import kr.hhplus.be.server.balance.domain.UserBalance;
import kr.hhplus.be.server.balance.repository.UserBalanceRepository;
import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.coupon.application.IssueCouponUseCase;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.order.application.CreateOrderUseCase;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;
import kr.hhplus.be.server.support.TestDataHelper;
import lombok.extern.slf4j.Slf4j;

/**
 * 분산락 통합 테스트
 * - Redis TestContainers 사용
 * - 실제 동시성 제어 검증
 */
@Slf4j
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class DistributedLockIntegrationTest {

    @Autowired
    private CreateOrderUseCase createOrderUseCase;

    @Autowired
    private ChargeBalanceUseCase chargeBalanceUseCase;

    @Autowired
    private IssueCouponUseCase issueCouponUseCase;

    @Autowired
    private TestDataHelper testDataHelper;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private UserBalanceRepository userBalanceRepository;

    @Autowired
    private CouponRepository couponRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private Product testProduct;
    private UserBalance testUserBalance;
    private Coupon testCoupon;

    @BeforeEach
    void setUp() {
        // 테스트 데이터 생성 - Setter 사용 금지 원칙 준수
        testProduct = testDataHelper.createTestProduct();
        testUserBalance = testDataHelper.createTestUserBalance(1L);
        testCoupon = testDataHelper.createTestCoupon();
    }

    @AfterEach
    void tearDown() {
        // 각 테스트 후 데이터 정리는 하지 않음 (실제 동시성 테스트를 위해)
        // TestContainers가 자동으로 격리를 제공
    }

    @Test
    @DisplayName("동시 주문 처리 시 분산락으로 재고 정확성 보장")
    void 동시_주문_처리시_분산락으로_재고_정확성_보장() throws InterruptedException {
        // Given
        int threadCount = 30; // 30명 × 5개 = 150개 요청 > 재고 100개 → 재고 초과 경합 상황
        int orderQuantity = 5; // 각각 5개씩 주문
        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch countDownLatch = new CountDownLatch(threadCount);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger failCount = new AtomicInteger();
        java.util.Queue<String> failureTypes = new java.util.concurrent.ConcurrentLinkedQueue<>();

        // 테스트용 사용자들 미리 생성 (Setter 사용 금지 원칙 준수)
        testDataHelper.createMultipleUserBalances(threadCount, BigDecimal.valueOf(100000));

        // When
        for (int i = 0; i < threadCount; i++) {
            final long userId = i + 1;
            executorService.submit(() -> {
                try {

                    // 주문 요청 생성
                    CreateOrderRequest orderRequest = new CreateOrderRequest(
                            userId,
                            List.of(new OrderItemRequest(testProduct.getId(), orderQuantity)),
                            null // 쿠폰 없음
                    );

                    createOrderUseCase.execute(
                            new kr.hhplus.be.server.order.application.CreateOrderCommand(orderRequest));
                    successCount.incrementAndGet();

                } catch (Exception e) {
                    failCount.incrementAndGet();
                    failureTypes.add(e.getClass().getSimpleName());
                    log.debug("주문 실패: {}", e.getMessage());
                } finally {
                    countDownLatch.countDown();
                }
            });
        }

        assertThat(countDownLatch.await(60, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        executorService.shutdown();

        // Then: 재고 100개를 5개씩이면 정확히 20건 성공, 10건은 재고 부족으로 실패, 재고 0
        // 과거에는 "재고 = 100 - 성공×5, 성공 ≤ 20, 실패 > 0"만 봐서, 30건이 전부 다른 이유로 실패해도 통과했다.
        Product updatedProduct = productRepository.findById(testProduct.getId()).orElseThrow();
        assertThat(successCount.get()).isEqualTo(20);
        assertThat(failCount.get()).isEqualTo(10);
        assertThat(updatedProduct.getStockQuantity()).isZero();
        // 실패는 모두 재고 부족이어야 한다 (락 대기 시간 초과 같은 다른 실패가 섞이면 안 됨)
        assertThat(failureTypes).containsOnly("InsufficientStockException");

        log.info("주문 처리 결과 - 성공: {}, 실패: {}, 남은 재고: {}",
                successCount.get(), failCount.get(), updatedProduct.getStockQuantity());
    }

    @Test
    @DisplayName("상품 구성이 다른 주문이 같은 상품을 동시에 살 때도 재고가 정확하다")
    void 상품_구성이_다른_주문이_겹치는_상품을_동시에_주문해도_재고가_정확하다() throws InterruptedException {
        // Given: 주문 [A] 20건과 주문 [A, B] 20건이 상품 A를 놓고 경쟁
        // 과거 락 키는 "상품 목록 전체" 하나였다(products:A / products:A,B).
        // 키가 달라 서로 막지 못했고, 실측에서 판매 40개 중 18개의 재고 차감이 사라졌다.
        Product productA = testDataHelper.createTestProduct("겹침 상품 A", BigDecimal.valueOf(1000), 100);
        Product productB = testDataHelper.createTestProduct("겹침 상품 B", BigDecimal.valueOf(1000), 100);

        int ordersPerGroup = 20;
        int threadCount = ordersPerGroup * 2;
        long firstUserId = 9001L;
        for (int i = 0; i < threadCount; i++) {
            testDataHelper.createUserBalanceWithAmount(firstUserId + i, BigDecimal.valueOf(100000));
        }

        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threadCount);
        AtomicInteger onlyASuccess = new AtomicInteger();
        AtomicInteger bothSuccess = new AtomicInteger();

        // When: 모든 스레드를 대기시킨 뒤 동시에 출발
        for (int i = 0; i < threadCount; i++) {
            final long userId = firstUserId + i;
            final boolean onlyA = i < ordersPerGroup;
            executorService.submit(() -> {
                try {
                    start.await();
                    List<OrderItemRequest> items = onlyA
                            ? List.of(new OrderItemRequest(productA.getId(), 1))
                            : List.of(new OrderItemRequest(productB.getId(), 1),
                                    new OrderItemRequest(productA.getId(), 1));
                    createOrderUseCase.execute(
                            new kr.hhplus.be.server.order.application.CreateOrderCommand(
                                    new CreateOrderRequest(userId, items, null)));
                    (onlyA ? onlyASuccess : bothSuccess).incrementAndGet();
                } catch (Exception e) {
                    log.debug("주문 실패: {}", e.getMessage());
                } finally {
                    done.countDown();
                }
            });
        }
        start.countDown();
        done.await();
        executorService.shutdown();

        // Then: 성공한 주문 수만큼 정확히 차감 (재고가 충분하므로 전부 성공해야 함)
        int stockA = productRepository.findById(productA.getId()).orElseThrow().getStockQuantity();
        int stockB = productRepository.findById(productB.getId()).orElseThrow().getStockQuantity();

        log.info("겹침 주문 결과 - [A] 성공: {}, [A,B] 성공: {}, A 재고: {}, B 재고: {}",
                onlyASuccess.get(), bothSuccess.get(), stockA, stockB);

        assertThat(onlyASuccess.get() + bothSuccess.get()).isEqualTo(threadCount);
        assertThat(stockA).isEqualTo(100 - (onlyASuccess.get() + bothSuccess.get()));
        assertThat(stockB).isEqualTo(100 - bothSuccess.get());
    }

    @Test
    @DisplayName("순서 안전장치: 이미 열린 트랜잭션 안에서 락을 잡으려 하면 거부한다")
    void 트랜잭션_안에서_락을_잡으면_거부한다() {
        // Given: 호출하는 쪽이 먼저 트랜잭션을 연 상황 (트랜잭션 → 락 순서)
        // 이대로 실행되면 락이 커밋보다 먼저 풀려, 다른 요청이 커밋 전 값을 읽는다
        long userId = 9501L;
        testDataHelper.createUserBalanceWithAmount(userId, BigDecimal.valueOf(10_000));

        // When & Then
        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status ->
                chargeBalanceUseCase.execute(new ChargeBalanceCommand(userId, BigDecimal.valueOf(5_000)))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("락은 트랜잭션보다 먼저");

        // 충전은 실행되지 않음
        assertThat(userBalanceRepository.findByUserId(userId).orElseThrow().getBalance())
                .isEqualByComparingTo(BigDecimal.valueOf(10_000));
    }

    @Test
    @DisplayName("순서 안전장치: 같은 메서드에 락과 트랜잭션이 함께 있으면 @Order로 락이 먼저라 정상 동작한다")
    void 같은_메서드의_락과_트랜잭션은_정상_동작한다() {
        // Given: 주문 UseCase는 @DistributedLock과 @Transactional이 같은 메서드에 붙어 있다.
        // 락 Aspect가 HIGHEST_PRECEDENCE로 바깥에 있으므로, 안전장치가 확인하는 시점엔 트랜잭션이 아직 없다
        long userId = 9502L;
        testDataHelper.createUserBalanceWithAmount(userId, BigDecimal.valueOf(100_000));
        Product product = testDataHelper.createTestProduct("순서 확인 상품", BigDecimal.valueOf(10_000), 10);

        // When
        var response = createOrderUseCase.execute(new kr.hhplus.be.server.order.application.CreateOrderCommand(
                new CreateOrderRequest(userId, List.of(new OrderItemRequest(product.getId(), 1)), null)));

        // Then
        assertThat(response.status()).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("동시 쿠폰 발급 시 분산락으로 중복 발급 방지")
    void 동시_쿠폰_발급시_분산락으로_중복_발급_방지() throws InterruptedException {
        // Given
        int threadCount = 15; // 발급 가능 수량(10)보다 많은 요청
        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch countDownLatch = new CountDownLatch(threadCount);
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger failCount = new AtomicInteger();

        // When
        for (int i = 0; i < threadCount; i++) {
            final long userId = i + 1;
            executorService.submit(() -> {
                try {
                    issueCouponUseCase.execute(
                            new kr.hhplus.be.server.coupon.application.IssueCouponCommand(
                                    testCoupon.getId(), userId));
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    failCount.incrementAndGet();
                    log.debug("쿠폰 발급 실패: {}", e.getMessage());
                } finally {
                    countDownLatch.countDown();
                }
            });
        }

        countDownLatch.await();

        // Then
        Coupon updatedCoupon = couponRepository.findById(testCoupon.getId()).orElseThrow();

        // 발급 가능 수량만큼만 성공해야 함
        assertThat(successCount.get()).isEqualTo(10);
        assertThat(failCount.get()).isEqualTo(5);
        assertThat(updatedCoupon.getIssuedQuantity()).isEqualTo(10);

        log.info("쿠폰 발급 결과 - 성공: {}, 실패: {}, 발급된 수량: {}",
                successCount.get(), failCount.get(), updatedCoupon.getIssuedQuantity());
    }

    @Test
    @DisplayName("동시 잔액 충전 시 분산락으로 정확성 보장")
    void 동시_잔액_충전시_분산락으로_정확성_보장() throws InterruptedException {
        // Given
        int threadCount = 10;
        BigDecimal chargeAmount = BigDecimal.valueOf(10000);
        ExecutorService executorService = Executors.newFixedThreadPool(threadCount);
        CountDownLatch countDownLatch = new CountDownLatch(threadCount);
        AtomicInteger successCount = new AtomicInteger();

        // 시작 잔액을 고정값으로 가정하지 않고 실제로 읽는다.
        // setUp이 테스트마다 사용자 1에게 충전을 더하고 이 클래스는 DB를 비우지 않으므로,
        // 실행 순서에 따라 시작 잔액이 달라진다 (테스트를 추가하자 순서가 바뀌어 실패했다)
        BigDecimal initialBalance = userBalanceRepository.findByUserId(testUserBalance.getUserId())
                .orElseThrow().getBalance();

        // When
        for (int i = 0; i < threadCount; i++) {
            executorService.submit(() -> {
                try {
                    chargeBalanceUseCase.execute(
                            new kr.hhplus.be.server.balance.application.ChargeBalanceCommand(
                                    testUserBalance.getUserId(), chargeAmount));
                    successCount.incrementAndGet();
                } catch (Exception e) {
                    log.debug("잔액 충전 실패: {}", e.getMessage());
                } finally {
                    countDownLatch.countDown();
                }
            });
        }

        countDownLatch.await();

        // Then
        UserBalance updatedBalance = userBalanceRepository.findByUserId(testUserBalance.getUserId()).orElseThrow();

        // 초기 잔액 + (성공한 충전 횟수 * 충전 금액)
        BigDecimal expectedBalance = initialBalance
                .add(chargeAmount.multiply(BigDecimal.valueOf(successCount.get())));

        assertThat(updatedBalance.getBalance()).isEqualByComparingTo(expectedBalance);
        assertThat(successCount.get()).isEqualTo(threadCount); // 모든 충전이 성공해야 함

        log.info("잔액 충전 결과 - 성공: {}, 최종 잔액: {}",
                successCount.get(), updatedBalance.getBalance());
    }
}