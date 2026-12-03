package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import kr.hhplus.be.server.balance.repository.UserBalanceRepository;
import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.coupon.application.IssueCouponCommand;
import kr.hhplus.be.server.coupon.application.IssueCouponUseCase;
import kr.hhplus.be.server.coupon.consumer.CouponIssueConsumer;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.event.CouponIssueEvent;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import kr.hhplus.be.server.order.application.CreateOrderCommand;
import kr.hhplus.be.server.order.application.CreateOrderUseCase;
import kr.hhplus.be.server.order.dto.CreateOrderRequest;
import kr.hhplus.be.server.order.dto.OrderItemRequest;
import kr.hhplus.be.server.order.dto.OrderResponse;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.support.TestDataHelper;
import lombok.extern.slf4j.Slf4j;

/**
 * 공유 자원 정합성 통합 테스트
 *
 * "같은 기능을 여러 명이 동시에 호출"하는 테스트는 같은 락 키끼리의 경쟁만 확인한다.
 * 이 테스트는 실제로 버그가 났던 경우, 즉 **서로 다른 경로나 서로 다른 락 키가 같은 자원을 건드리는**
 * 경우를 자원별로 검증한다.
 */
@Slf4j
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
class SharedResourceConsistencyIntegrationTest {

    @Autowired
    private CreateOrderUseCase createOrderUseCase;
    @Autowired
    private IssueCouponUseCase issueCouponUseCase;
    @Autowired
    private CouponIssueConsumer couponIssueConsumer;
    @Autowired
    private TestDataHelper testDataHelper;
    @Autowired
    private UserBalanceRepository userBalanceRepository;
    @Autowired
    private CouponRepository couponRepository;
    @Autowired
    private UserCouponRepository userCouponRepository;
    @Autowired
    private kr.hhplus.be.server.coupon.service.RedisCouponService redisCouponService;

    @Test
    @DisplayName("잔액: 같은 사용자가 서로 다른 상품을 동시에 주문해도 결제한 만큼 정확히 차감된다")
    void 같은_사용자의_동시_주문은_잔액을_정확히_차감한다() throws Exception {
        // Given: 상품이 서로 달라 상품 락은 겹치지 않는다. 잔액이라는 같은 자원만 공유한다.
        // 과거 실측: 5건이 425,000원을 결제했는데 잔액은 120,000원만 줄었다.
        long userId = 9101L;
        testDataHelper.createUserBalanceWithAmount(userId, BigDecimal.valueOf(1_000_000));

        List<Product> products = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            products.add(testDataHelper.createTestProduct("잔액 경쟁 상품 " + i, BigDecimal.valueOf(10_000), 100));
        }

        // When
        List<OrderResponse> succeeded = runConcurrently(products.stream()
                .map(product -> (Callable<OrderResponse>) () -> createOrderUseCase.execute(
                        new CreateOrderCommand(new CreateOrderRequest(userId,
                                List.of(new OrderItemRequest(product.getId(), 1)), null))))
                .toList());

        // Then
        BigDecimal paid = succeeded.stream().map(OrderResponse::finalAmount).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal balance = userBalanceRepository.findByUserId(userId).orElseThrow().getBalance();
        log.info("잔액 경쟁 결과 - 성공 주문: {}, 결제 합계: {}, 남은 잔액: {}", succeeded.size(), paid, balance);

        assertThat(succeeded).hasSize(5);
        assertThat(balance).isEqualByComparingTo(BigDecimal.valueOf(1_000_000).subtract(paid));
    }

    @Test
    @DisplayName("쿠폰 사용: 쿠폰 한 장으로 동시에 여러 주문을 해도 할인은 한 번만 적용된다")
    void 쿠폰_한_장은_동시_주문에서도_한_번만_쓰인다() throws Exception {
        // Given: 쿠폰 1장, 서로 다른 상품 주문 3건이 같은 쿠폰을 동시에 사용
        // 과거 실측: 쿠폰 1장이 주문 2건에 모두 할인으로 적용됐다.
        long userId = 9201L;
        testDataHelper.createUserBalanceWithAmount(userId, BigDecimal.valueOf(1_000_000));
        Coupon coupon = testDataHelper.createLimitedCoupon(10);
        issueCouponUseCase.execute(new IssueCouponCommand(coupon.getId(), userId));

        List<Product> products = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            products.add(testDataHelper.createTestProduct("쿠폰 경쟁 상품 " + i, BigDecimal.valueOf(10_000), 100));
        }

        // When
        List<OrderResponse> succeeded = runConcurrently(products.stream()
                .map(product -> (Callable<OrderResponse>) () -> createOrderUseCase.execute(
                        new CreateOrderCommand(new CreateOrderRequest(userId,
                                List.of(new OrderItemRequest(product.getId(), 1)), coupon.getId()))))
                .toList());

        // Then
        long discounted = succeeded.stream()
                .filter(order -> order.discountAmount().compareTo(BigDecimal.ZERO) > 0)
                .count();
        UserCoupon userCoupon = userCouponRepository.findByUserIdAndCouponId(userId, coupon.getId()).orElseThrow();
        log.info("쿠폰 경쟁 결과 - 성공 주문: {}, 할인 적용 주문: {}, 쿠폰 상태: {}",
                succeeded.size(), discounted, userCoupon.getStatus());

        assertThat(discounted).isEqualTo(1);
        assertThat(userCoupon.getStatus()).isEqualTo(UserCoupon.CouponStatus.USED);
    }

    @Test
    @DisplayName("쿠폰 발급 수량: 비동기로 발급된 쿠폰도 수량에 반영되어, 동기 발급과 합쳐도 총량을 넘지 않는다")
    void 비동기_발급분도_발급_수량에_반영되어_총량을_넘지_않는다() throws Exception {
        // Given: 총량 10장 중 6장을 비동기 경로(컨슈머)로 발급
        // 과거: 컨슈머가 issued_quantity를 올리지 않아, 동기 경로는 여전히 10장이 남았다고 봤다.
        Coupon coupon = testDataHelper.createLimitedCoupon(10);
        for (long userId = 9301L; userId <= 9306L; userId++) {
            couponIssueConsumer.handleCouponIssue(
                    CouponIssueEvent.create(coupon.getId(), userId, null), "coupon:" + coupon.getId(), 0, 0L, null);
        }

        // When: 다른 사용자 10명이 동기 경로로 동시에 발급 시도
        List<Long> syncUsers = new ArrayList<>();
        for (long userId = 9401L; userId <= 9410L; userId++) {
            syncUsers.add(userId);
        }
        runConcurrently(syncUsers.stream()
                .map(userId -> (Callable<Object>) () -> issueCouponUseCase.execute(
                        new IssueCouponCommand(coupon.getId(), userId)))
                .toList());

        // Then: 비동기 6 + 동기 4 = 정확히 10장
        int issuedRows = userCouponRepository.findAll().stream()
                .filter(userCoupon -> userCoupon.getCouponId().equals(coupon.getId()))
                .toList().size();
        int issuedQuantity = couponRepository.findById(coupon.getId()).orElseThrow().getIssuedQuantity();
        log.info("쿠폰 수량 결과 - 실제 발급 행: {}, issued_quantity: {}", issuedRows, issuedQuantity);

        assertThat(issuedRows).isEqualTo(10);
        assertThat(issuedQuantity).isEqualTo(10);
    }

    @Test
    @DisplayName("쿠폰 발급 메시지 재전달: 같은 메시지가 동시에 여러 번 처리돼도 한 장만 발급되고 모두 성공으로 끝난다")
    void 같은_발급_메시지가_동시에_재전달돼도_한_장만_발급되고_성공으로_끝난다() throws Exception {
        // Given: at-least-once라 같은 메시지가 다시 올 수 있다. 리밸런스 중에는 두 컨슈머가 동시에 처리하기도 한다.
        // 과거: 늦게 INSERT한 쪽이 유니크 제약에 걸리면 이를 일반 실패로 처리해 예외를 던지고 요청 상태를 FAILED로 덮었다.
        // (실제 Kafka에서는 재시도가 COMPLETED로 되돌려 놓지만, 그 사이 사용자는 '실패'를 보고 성공 건이 DLT 후보가 된다)
        Coupon coupon = testDataHelper.createLimitedCoupon(100);
        long userId = 9501L;
        String requestId = java.util.UUID.randomUUID().toString();
        CouponIssueEvent event = CouponIssueEvent.create(coupon.getId(), userId, requestId);

        // When: 같은 메시지를 8번 동시에 처리
        List<Callable<Boolean>> deliveries = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            deliveries.add(() -> {
                couponIssueConsumer.handleCouponIssue(event, "coupon:" + coupon.getId(), 0, 0L, event.eventId());
                return true;
            });
        }
        List<Boolean> succeeded = runConcurrently(deliveries);

        // Then: 모든 처리가 예외 없이 끝나고, 발급은 정확히 1장, 요청 상태는 COMPLETED
        int issuedRows = userCouponRepository.findByUserId(userId).stream()
                .filter(userCoupon -> userCoupon.getCouponId().equals(coupon.getId()))
                .toList().size();
        int issuedQuantity = couponRepository.findById(coupon.getId()).orElseThrow().getIssuedQuantity();
        String status = redisCouponService.getRequestStatus(requestId).status();
        log.info("재전달 결과 - 예외 없이 끝난 처리: {}/8, 발급 행: {}, issued_quantity: {}, 요청 상태: {}",
                succeeded.size(), issuedRows, issuedQuantity, status);

        assertThat(succeeded).hasSize(8);
        assertThat(issuedRows).isEqualTo(1);
        assertThat(issuedQuantity).isEqualTo(1);
        assertThat(status).isEqualTo("COMPLETED");
    }

    /**
     * 작업들을 동시에 출발시키고, 성공한 결과만 모은다 (실패는 정상적인 거절일 수 있으므로 로그만 남김)
     */
    private <T> List<T> runConcurrently(List<Callable<T>> tasks) throws InterruptedException {
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<T> results = Collections.synchronizedList(new ArrayList<>());

        for (Callable<T> task : tasks) {
            executor.submit(() -> {
                try {
                    start.await();
                    results.add(task.call());
                } catch (Exception e) {
                    log.info("동시 작업 실패: {}", e.getMessage());
                }
            });
        }
        start.countDown();
        executor.shutdown();
        executor.awaitTermination(60, TimeUnit.SECONDS);
        return results;
    }
}
