package kr.hhplus.be.server.concurrency;

import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import kr.hhplus.be.server.common.test.UniqueIds;
import kr.hhplus.be.server.balance.dto.BalanceResponse;
import kr.hhplus.be.server.balance.service.BalanceService;
import kr.hhplus.be.server.common.test.IntegrationTestBase;
import kr.hhplus.be.server.coupon.dto.AvailableCouponResponse;
import kr.hhplus.be.server.coupon.service.CouponService;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.product.service.ProductService;

import static org.assertj.core.api.Assertions.assertThat;
import lombok.extern.slf4j.Slf4j;

/**
 * 동시성 제어 통합 테스트 - FIRST 원칙 준수
 * Fast, Independent, Repeatable, Self-Validating, Timely
 */
@Slf4j
@DisplayName("동시성 제어 통합 테스트")
class ConcurrencyIntegrationTest extends IntegrationTestBase {

    @Autowired
    private BalanceService balanceService;

    // 분산락은 UseCase에 적용되므로, 락 검증은 UseCase 경로로 호출해야 한다
    @Autowired
    private kr.hhplus.be.server.balance.application.ChargeBalanceUseCase chargeBalanceUseCase;

    @Autowired
    private ProductService productService;

    @Autowired
    private CouponService couponService;

    @Autowired
    private kr.hhplus.be.server.product.repository.ProductRepository productRepository;

    @Autowired
    private kr.hhplus.be.server.coupon.repository.CouponRepository couponRepository;

    @Autowired
    private kr.hhplus.be.server.coupon.application.IssueCouponUseCase issueCouponUseCase;

    @Autowired
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @BeforeEach
    void setUp() {
        // 각 테스트가 독립적으로 실행되도록 데이터 준비
        setupTestData();
    }

    @Test
    @DisplayName("분산락을 통한 동시 잔액 충전 정합성 검증")
    void testDistributedLockBalance() throws Exception {
        // Given
        Long userId = UniqueIds.nextUserId();
        BigDecimal chargeAmount = new BigDecimal("10000");
        int concurrentUsers = 10;
        
        AtomicInteger successCount = new AtomicInteger(0);
        AtomicInteger failCount = new AtomicInteger(0);

        // When - 동시 충전 실행 (분산락으로 순차 처리)
        List<CompletableFuture<Void>> futures = IntStream.range(0, concurrentUsers)
                .mapToObj(i -> CompletableFuture.runAsync(() -> {
                    try {
                        chargeBalanceUseCase.execute(
                                new kr.hhplus.be.server.balance.application.ChargeBalanceCommand(
                                        userId, chargeAmount));
                        successCount.incrementAndGet();
                    } catch (Exception e) {
                        failCount.incrementAndGet();
                        System.err.println("충전 실패: " + e.getMessage());
                    }
                }))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        // Then - 분산락에서는 성공한 요청만큼 잔액이 증가해야 함
        BalanceResponse result = balanceService.getUserBalance(userId);
        BigDecimal expected = chargeAmount.multiply(new BigDecimal(successCount.get()));
        
        // 같은 사용자의 충전은 락을 기다려 순서대로 처리되므로 전부 성공해야 한다
        // (과거 "성공 > 0"만 봐서 락 대기 시간 초과로 충전이 빠져도 통과했다)
        assertThat(successCount.get()).isEqualTo(concurrentUsers);
        assertThat(result.balance()).isEqualByComparingTo(expected);
        
        log.info("분산락 테스트 결과 - 성공: {}, 실패: {}", successCount.get(), failCount.get());
    }

    @Test
    @DisplayName("비관적 락을 통한 동시 재고 차감 정합성 검증")
    void testPessimisticLockStock() throws Exception {
        // Given
        List<ProductResponse> products = productService.getAllProducts();
        ProductResponse testProduct = products.get(0);
        Long productId = testProduct.id();
        int initialStock = testProduct.stockQuantity();
        int concurrentOrders = Math.min(8, Math.max(5, initialStock / 2));

        AtomicInteger successCount = new AtomicInteger(0);

        // When - 동시 주문 실행
        List<CompletableFuture<Void>> futures = IntStream.range(0, concurrentOrders)
                .mapToObj(i -> CompletableFuture.runAsync(() -> {
                    try {
                        // 트랜잭션은 진입점이 연다. 서비스를 트랜잭션 없이 부르면 원자적 UPDATE가 거부된다.
                        // (과거 이 테스트는 그 거부를 "재고 부족"으로 삼켜, 성공 0건으로도 통과하고 있었다)
                        transactionTemplate.executeWithoutResult(status -> productService.reduceStock(productId, 1));
                        successCount.incrementAndGet();
                    } catch (Exception e) {
                        // 재고 부족은 예상된 상황
                    }
                }))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        // Then
        ProductResponse finalProduct = productService.getProduct(productId);
        // 주문 수(최대 8)가 재고보다 적으니 전부 성공해야 한다 (과거 "성공 > 0"만 확인)
        assertThat(initialStock).isGreaterThanOrEqualTo(concurrentOrders);
        assertThat(successCount.get()).isEqualTo(concurrentOrders);
        assertThat(finalProduct.stockQuantity()).isEqualTo(initialStock - concurrentOrders);
    }

    @Test
    @DisplayName("이중 방어 전략을 통한 동시 쿠폰 발급 정합성 검증")
    void testDoubleDefenseIssuance() throws Exception {
        // Given
        List<AvailableCouponResponse> coupons = couponService.getAvailableCoupons();
        AvailableCouponResponse testCoupon = coupons.get(0);
        Long couponId = testCoupon.id();
        int availableQuantity = testCoupon.remainingQuantity();
        int concurrentRequests = Math.min(20, availableQuantity * 2);

        AtomicInteger successCount = new AtomicInteger(0);

        // When - 동시 발급 요청
        List<CompletableFuture<Void>> futures = IntStream.range(0, concurrentRequests)
                .mapToObj(userId -> CompletableFuture.runAsync(() -> {
                    try {
                        // 실제 진입점(분산락 + 트랜잭션)을 거친다
                        issueCouponUseCase.execute(new kr.hhplus.be.server.coupon.application.IssueCouponCommand(
                                couponId, (long) userId + 5000));
                        successCount.incrementAndGet();
                    } catch (Exception e) {
                        // 중복 발급 차단은 예상된 상황
                    }
                }))
                .toList();

        CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).join();

        // Then - 발급된 쿠폰 수가 가용 수량을 초과하지 않음을 검증
        // 서로 다른 사용자라 남은 수량만큼 정확히 발급돼야 하고, DB 발급 수량도 그만큼 늘어야 한다
        // (과거 "0 < 성공 ≤ 남은 수량"만 봐서 19건이 엉뚱한 이유로 실패해도 통과했다)
        int expectedIssued = Math.min(concurrentRequests, availableQuantity);
        assertThat(successCount.get()).isEqualTo(expectedIssued);
        AvailableCouponResponse after = couponService.getCoupon(couponId);
        assertThat(after.remainingQuantity()).isEqualTo(availableQuantity - expectedIssued);
    }

    private void setupTestData() {
        try {
            // 상품 데이터 확인 및 생성
            // 테스트 데이터는 저장소로 직접 만든다 (서비스의 생성 메서드는 운영 코드에서 쓰이지 않아 제거됨)
            List<ProductResponse> products = productService.getAllProducts();
            if (products.isEmpty()) {
                productRepository.save(new kr.hhplus.be.server.product.domain.Product(
                        "동시성 테스트 상품", new BigDecimal("10000"), 20));
            }

            // 쿠폰 데이터 확인 및 생성
            List<AvailableCouponResponse> coupons = couponService.getAvailableCoupons();
            if (coupons.isEmpty()) {
                couponRepository.save(new kr.hhplus.be.server.coupon.domain.Coupon(
                        "동시성 테스트 쿠폰",
                        kr.hhplus.be.server.coupon.domain.Coupon.DiscountType.FIXED,
                        new BigDecimal("5000"),
                        10,
                        new BigDecimal("5000"),
                        new BigDecimal("10000"),
                        java.time.LocalDateTime.now().plusDays(30)));
            }
        } catch (Exception e) {
            throw new RuntimeException("테스트 데이터 설정 실패", e);
        }
    }
}