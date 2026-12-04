package kr.hhplus.be.server.coupon.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.hhplus.be.server.common.event.EventPublisher;
import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueRequest;
import kr.hhplus.be.server.coupon.dto.AsyncCouponIssueResponse;
import kr.hhplus.be.server.coupon.event.CouponIssueEvent;
import kr.hhplus.be.server.coupon.event.CouponIssueRequestEvent;
import kr.hhplus.be.server.coupon.exception.CouponAlreadyIssuedException;
import kr.hhplus.be.server.coupon.exception.CouponExhaustedException;
import kr.hhplus.be.server.coupon.exception.CouponNotFoundException;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Redis 기반 비동기 쿠폰 발급 서비스
 * 
 * 핵심 구현 방식:
 * 1. Redis Set을 활용한 중복 발급 방지 (O(1) 검증)
 * 2. Redis String을 활용한 재고 관리 (원자성 보장)
 * 3. Redis Sorted Set을 활용한 비동기 처리 큐
 * 4. UUID 기반 요청 상태 추적
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RedisCouponService {

    // StringRedisTemplate: 카운터(DECR/INCR)는 순수 문자열 저장이 필수
    // (JSON 직렬화기는 "10"처럼 따옴표가 붙어 Redis 정수 연산 불가)
    private final StringRedisTemplate redisTemplate;
    private final CouponRepository couponRepository;
    private final ObjectMapper objectMapper;
    private final EventPublisher eventPublisher;

    // Redis 키 패턴
    private static final String COUPON_ISSUED_KEY = "coupon:issued:"; // + couponId
    private static final String COUPON_STOCK_KEY = "coupon:stock:"; // + couponId
    private static final String COUPON_QUEUE_KEY = "coupon:queue:processing";
    private static final String REQUEST_STATUS_KEY = "coupon:request:"; // + requestId

    // Redis 타입 변환 유틸리티
    private String toRedisString(Long value) {
        return value != null ? value.toString() : null;
    }

    private String toRedisString(Integer value) {
        return value != null ? value.toString() : null;
    }

    /**
     * 선착순 쿠폰 발급 요청 (비동기)
     * 
     * 1단계: Redis 필터링 (빠른 실패)
     * 2단계: 비동기 큐에 요청 추가
     */
    public AsyncCouponIssueResponse requestCouponIssueAsync(AsyncCouponIssueRequest request) {
        String requestId = UUID.randomUUID().toString();
        Long userId = request.userId();
        Long couponId = request.couponId();
        LocalDateTime requestedAt = LocalDateTime.now();

        log.info("🎫 비동기 쿠폰 발급 요청: requestId={}, userId={}, couponId={}",
                requestId, userId, couponId);

        // 롤백은 "실제로 수행된 단계"만 되돌린다.
        // 과거에는 모든 실패에서 INCR + SREM을 실행해, 중복 요청이 기존 발급 기록을 지우고
        // 재고 소진 요청마다 재고가 1씩 늘어나는(10 → 0 → 20) 문제가 있었다.
        boolean claimed = false;
        boolean decremented = false;

        try {
            // 1단계: Redis 기반 빠른 검증 (읽기 전용 - 대부분의 거절을 쓰기 없이 걸러낸다)
            validateFromRedis(userId, couponId);

            // 2단계: 발급 자격 선점 (SADD 반환값으로 원자적 중복 판정)
            // isMember 확인과 SADD 사이에 같은 사용자의 동시 요청이 끼어드는 경쟁을 막는다.
            if (!claimIssuance(userId, couponId)) {
                log.warn("❌ 중복 발급 방지(동시 요청): userId={}, couponId={}", userId, couponId);
                throw new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED);
            }
            claimed = true;

            // 3단계: 재고 차감 (원자적 연산)
            if (!decrementStock(couponId)) {
                log.warn("❌ 쿠폰 재고 소진: couponId={}", couponId);
                throw new CouponExhaustedException(ErrorCode.COUPON_EXHAUSTED);
            }
            decremented = true;

            // 4단계: 요청 상태(PENDING)를 발행보다 먼저 저장
            // 과거에는 발행 후에 저장해서, 컨슈머가 그 사이에 처리를 끝내고 COMPLETED를 쓰면
            // 뒤늦게 저장된 PENDING이 덮어써 폴링이 영원히 PENDING을 반환할 수 있었다.
            // 컨슈머는 메시지가 발행된 뒤에만 시작하므로, 먼저 저장하면 COMPLETED가 항상 나중에 쓰인다.
            AsyncCouponIssueResponse response = AsyncCouponIssueResponse.pending(requestId, requestedAt);
            saveRequestStatus(requestId, response);

            // 5단계: Kafka로 쿠폰 발급 이벤트 발행 (실패하면 catch에서 FAILED로 바꾸고 Redis를 되돌림)
            CouponIssueEvent couponIssueEvent = CouponIssueEvent.create(couponId, userId, requestId);
            eventPublisher.publishEvent(couponIssueEvent);

            log.info("📤 Kafka로 쿠폰 발급 이벤트 발행: requestId={}, eventId={}",
                    requestId, couponIssueEvent.eventId());

            log.info("✅ 쿠폰 발급 요청 접수: requestId={}", requestId);
            return response;

        } catch (Exception e) {
            log.error("❌ 쿠폰 발급 요청 실패: requestId={}, error={}", requestId, e.getMessage());

            // 실패 시 수행된 단계만 롤백
            rollbackRedisState(userId, couponId, claimed, decremented);

            AsyncCouponIssueResponse failedResponse = AsyncCouponIssueResponse.failed(
                    requestId, requestedAt, LocalDateTime.now(), e.getMessage());
            saveRequestStatus(requestId, failedResponse);

            throw e;
        }
    }

    /**
     * 요청 상태 조회 (폴링 API)
     */
    public AsyncCouponIssueResponse getRequestStatus(String requestId) {
        try {
            String statusJson = redisTemplate.opsForValue().get(REQUEST_STATUS_KEY + requestId);

            if (statusJson == null) {
                throw new IllegalArgumentException("존재하지 않는 요청 ID입니다: " + requestId);
            }

            return objectMapper.readValue(statusJson, AsyncCouponIssueResponse.class);

        } catch (JsonProcessingException e) {
            log.error("요청 상태 역직렬화 실패: requestId={}", requestId, e);
            throw new RuntimeException("요청 상태 조회 중 오류가 발생했습니다.");
        }
    }

    /**
     * 요청 상태를 완료로 전이 (Kafka Consumer가 DB 영속화 후 호출)
     *
     * 이 호출이 없으면 폴링 API가 영원히 PENDING을 반환한다.
     * 상태 키(coupon:request:*)의 형식·TTL·직렬화는 이 서비스가 단독으로 소유하고,
     * Consumer는 "완료됐다"는 사실만 알린다.
     */
    public void markRequestCompleted(String requestId, Long issuedCouponId) {
        LocalDateTime requestedAt = findRequestedAt(requestId);
        saveRequestStatus(requestId, AsyncCouponIssueResponse.completed(
                requestId, requestedAt, LocalDateTime.now(), issuedCouponId));
    }

    /**
     * 요청 상태를 실패로 전이 (Consumer 최종 처리 실패 시 호출)
     * 클라이언트가 PENDING 상태에 무한정 갇히지 않도록 한다.
     */
    public void markRequestFailed(String requestId, String errorMessage) {
        LocalDateTime requestedAt = findRequestedAt(requestId);
        saveRequestStatus(requestId, AsyncCouponIssueResponse.failed(
                requestId, requestedAt, LocalDateTime.now(), errorMessage));
    }

    /**
     * 기존 상태에서 요청 시각을 읽는다 (요청~완료 소요 시간 추적용).
     * 조회 실패 시 현재 시각으로 대체한다 - 상태 갱신 자체가 실패하는 것보다 낫다.
     */
    private LocalDateTime findRequestedAt(String requestId) {
        try {
            return getRequestStatus(requestId).requestedAt();
        } catch (Exception e) {
            log.warn("요청 시각 조회 실패, 현재 시각으로 대체: requestId={}", requestId);
            return LocalDateTime.now();
        }
    }

    /**
     * 쿠폰 재고를 Redis에 초기화
     * (관리자 기능 또는 애플리케이션 시작 시 호출)
     */
    /**
     * DB의 잔여 수량을 Redis 재고로 적재한다. 재고 키가 **없을 때만** 적재한다(SET NX).
     *
     * 이미 운영 중인 재고 카운터를 덮어쓰면 안 된다. Redis 재고는 요청 즉시 줄지만 DB 발급 수량은
     * 컨슈머가 처리한 뒤에야 늘어나므로, 처리 중인 요청이 있으면 DB 잔여 수량이 실제보다 많다.
     * 과거에는 매번 덮어써서, 이미 20장 나간 쿠폰의 재고가 다시 50으로 돌아갔다.
     *
     * @return 새로 적재했으면 true, 이미 재고 키가 있어 그대로 뒀으면 false
     */
    public boolean initializeCouponStock(Long couponId) {
        Coupon coupon = couponRepository.findById(couponId)
                .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

        String stockKey = COUPON_STOCK_KEY + couponId;
        Integer remainingStock = coupon.getRemainingQuantity();

        Boolean loaded = redisTemplate.opsForValue()
                .setIfAbsent(stockKey, toRedisString(remainingStock), Duration.ofDays(30));

        if (Boolean.TRUE.equals(loaded)) {
            log.info("🔄 쿠폰 재고 Redis 적재: couponId={}, stock={}", couponId, remainingStock);
            return true;
        }
        log.info("↪️ 쿠폰 재고가 이미 적재되어 있어 유지: couponId={}", couponId);
        return false;
    }

    /**
     * Redis 기반 빠른 검증
     */
    private void validateFromRedis(Long userId, Long couponId) {
        // 중복 발급 체크 (O(1) 연산)
        String issuedKey = COUPON_ISSUED_KEY + couponId;
        if (redisTemplate.opsForSet().isMember(issuedKey, toRedisString(userId))) {
            log.warn("❌ 중복 발급 방지: userId={}, couponId={}", userId, couponId);
            throw new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED);
        }

        // 재고 확인
        String stockKey = COUPON_STOCK_KEY + couponId;
        String stock = redisTemplate.opsForValue().get(stockKey);

        if (stock == null) {
            // Redis에 재고 정보가 없으면 DB에서 초기화
            initializeCouponStock(couponId);
            stock = redisTemplate.opsForValue().get(stockKey);
        }

        if (stock == null || Integer.parseInt(stock) <= 0) {
            log.warn("❌ 재고 부족: couponId={}, stock={}", couponId, stock);
            throw new CouponExhaustedException(ErrorCode.COUPON_EXHAUSTED);
        }
    }

    /**
     * 원자적 재고 차감
     */
    private boolean decrementStock(Long couponId) {
        String stockKey = COUPON_STOCK_KEY + couponId;
        Long remaining = redisTemplate.opsForValue().decrement(stockKey);

        if (remaining != null && remaining >= 0) {
            return true;
        } else {
            // 재고가 0 이하가 되면 다시 증가시켜 롤백
            redisTemplate.opsForValue().increment(stockKey);
            return false;
        }
    }

    /**
     * 발급 Set에 사용자를 추가해 발급 자격을 선점한다.
     *
     * @return 새로 추가됐으면 true, 이미 있던 사용자면 false (SADD 반환값 1/0)
     */
    private boolean claimIssuance(Long userId, Long couponId) {
        String issuedKey = COUPON_ISSUED_KEY + couponId;
        Long added = redisTemplate.opsForSet().add(issuedKey, toRedisString(userId));
        redisTemplate.expire(issuedKey, Duration.ofDays(30)); // TTL 설정
        return added != null && added > 0;
    }

    /**
     * 비동기 처리 큐에 요청 추가
     */
    private void addToProcessingQueue(CouponIssueRequestEvent event) {
        try {
            String eventJson = objectMapper.writeValueAsString(event);
            double score = System.currentTimeMillis(); // 타임스탬프 기반 순서 보장

            redisTemplate.opsForZSet().add(COUPON_QUEUE_KEY, eventJson, score);

            log.debug("📤 처리 큐 추가: requestId={}, score={}", event.getRequestId(), score);

        } catch (JsonProcessingException e) {
            log.error("이벤트 직렬화 실패: {}", event, e);
            throw new RuntimeException("요청 처리 중 오류가 발생했습니다.");
        }
    }

    /**
     * 요청 상태 저장
     */
    private void saveRequestStatus(String requestId, AsyncCouponIssueResponse response) {
        try {
            String statusJson = objectMapper.writeValueAsString(response);
            redisTemplate.opsForValue().set(
                    REQUEST_STATUS_KEY + requestId,
                    statusJson,
                    Duration.ofHours(24) // 24시간 TTL
            );

        } catch (JsonProcessingException e) {
            log.error("상태 저장 실패: requestId={}", requestId, e);
        }
    }

    /**
     * 실패 시 Redis 상태 롤백 - 이 요청이 실제로 바꾼 상태만 되돌린다.
     *
     * @param claimed     이 요청이 발급 Set에 사용자를 추가했는지
     * @param decremented 이 요청의 재고 차감이 성공했는지 (차감 실패분은 decrementStock이 이미 보상)
     */
    private void rollbackRedisState(Long userId, Long couponId, boolean claimed, boolean decremented) {
        try {
            if (decremented) {
                redisTemplate.opsForValue().increment(COUPON_STOCK_KEY + couponId);
            }
            if (claimed) {
                redisTemplate.opsForSet().remove(COUPON_ISSUED_KEY + couponId, toRedisString(userId));
            }

            log.debug("🔄 Redis 상태 롤백: userId={}, couponId={}, claimed={}, decremented={}",
                    userId, couponId, claimed, decremented);

        } catch (Exception e) {
            log.error("Redis 롤백 실패: userId={}, couponId={}", userId, couponId, e);
        }
    }

    /**
     * DB 저장에 끝내 실패한 발급의 Redis 선점을 되돌린다 (쿠폰 DLT 컨슈머가 호출하는 보상).
     *
     * 되돌리지 않으면 재고 1개가 사라진 채 남고, 발급 기록 때문에 사용자는 재요청도 할 수 없다.
     *
     * 발급 기록 삭제(SREM)가 실제로 지웠을 때만 재고를 늘린다(INCR). DLT 메시지가 다시 와도
     * 두 번째 SREM은 0을 반환하므로 재고가 두 번 늘지 않는다. 둘 사이에 실패하면 재고 1개가
     * 줄어든 채 남는데, 초과 발급보다 덜 발급하는 쪽이 안전하다.
     *
     * Redis 오류는 그대로 던진다(호출 측이 재시도하도록).
     *
     * @return 이번 호출로 실제로 되돌렸으면 true, 이미 되돌려져 있었으면 false
     */
    public boolean compensateFailedIssue(Long couponId, Long userId) {
        Long removed = redisTemplate.opsForSet().remove(COUPON_ISSUED_KEY + couponId, toRedisString(userId));
        if (removed == null || removed == 0) {
            log.info("보상 생략 - 발급 기록이 이미 없음: couponId={}, userId={}", couponId, userId);
            return false;
        }
        redisTemplate.opsForValue().increment(COUPON_STOCK_KEY + couponId);
        log.warn("↩️ 쿠폰 발급 보상 완료 - 발급 기록 삭제, 재고 +1: couponId={}, userId={}", couponId, userId);
        return true;
    }

    /**
     * 처리 큐 크기 조회 (모니터링용)
     */
    public Long getQueueSize() {
        return redisTemplate.opsForZSet().zCard(COUPON_QUEUE_KEY);
    }

    /**
     * 쿠폰별 현재 재고 조회 (모니터링용)
     */
    public Integer getCurrentStock(Long couponId) {
        String stockKey = COUPON_STOCK_KEY + couponId;
        String stock = redisTemplate.opsForValue().get(stockKey);
        return stock != null ? Integer.parseInt(stock) : null;
    }
}