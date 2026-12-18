package kr.hhplus.be.server.ranking.service;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import kr.hhplus.be.server.order.event.OrderCompletedEvent;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.product.service.ProductService;
import kr.hhplus.be.server.ranking.dto.ProductRankingResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Redis 기반 상품 랭킹 서비스
 * 
 * - @TransactionalEventListener 활용
 * - Redis Sorted Set 최적화
 * - 메타데이터 분리: 랭킹(Redis) + 상품정보(DB)
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ProductRankingService {

    private final RedisTemplate<String, Object> redisTemplate;
    private final ProductService productService;
    // 날짜 키의 기준 시간대 (Asia/Seoul). JVM 기본 시간대를 따르면 UTC 서버에서 일간 랭킹이 오전 9시에 바뀐다
    private final Clock clock;

    // Redis 키 패턴
    // {product}는 Redis 클러스터 해시 태그다. 중괄호 안의 문자열로만 슬롯을 정하므로 날짜가 달라도 모든 랭킹 키가
    // 같은 슬롯(같은 노드)에 모인다. 3일 랭킹의 ZUNIONSTORE는 여러 키를 함께 다루는 명령이라, 키가 서로 다른
    // 슬롯에 있으면 클러스터에서 CROSSSLOT 오류가 난다. (실측: 과거 키 ranking:product:daily:* 는 날짜마다 슬롯이
    // 달라 실패했고, 아래 catch가 당일 랭킹으로 대체해 "3일 랭킹"이 조용히 당일 데이터를 보여줬다)
    // 대가: 랭킹 데이터가 한 노드에 몰린다. 상품 수만큼의 작은 ZSet이라 문제가 되지 않는 규모다.
    private static final String DAILY_RANKING_KEY_PREFIX = "ranking:{product}:daily:";
    private static final String WEEKLY_RANKING_KEY_PREFIX = "ranking:{product}:3days:";

    /**
     * 주문 완료 이벤트 처리 - 랭킹 메트릭 수집
     * 
     * @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
     *                                   - 트랜잭션 커밋 후에만 실행되어 데이터 일관성 보장
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void handleOrderCompleted(OrderCompletedEvent event) {
        try {
            log.info("📊 랭킹 메트릭 수집: productId={}, quantity={}",
                    event.getProductId(), event.getQuantity());

            updateDailyRanking(event.getProductId(), event.getQuantity());

        } catch (Exception e) {
            log.error("❌ 랭킹 메트릭 수집 실패: productId={}", event.getProductId(), e);
            // 랭킹 업데이트 실패는 비즈니스 로직에 영향주지 않음
        }
    }

    /**
     * 일간 랭킹 업데이트
     */
    private void updateDailyRanking(Long productId, Integer quantity) {
        String dailyKey = DAILY_RANKING_KEY_PREFIX + LocalDate.now(clock);

        // Redis Sorted Set에 상품별 주문 수량 누적
        redisTemplate.opsForZSet().incrementScore(dailyKey, productId.toString(), quantity);

        // TTL 설정: 5일 후 자동 만료 (여유롭게 설정)
        redisTemplate.expire(dailyKey, Duration.ofDays(5));

        log.debug("📈 일간 랭킹 업데이트: key={}, productId={}, quantity={}",
                dailyKey, productId, quantity);
    }

    /**
     * 일간 TOP 랭킹 조회
     */
    public List<ProductRankingResponse> getDailyTopProducts(int limit) {
        String dailyKey = DAILY_RANKING_KEY_PREFIX + LocalDate.now(clock);
        return getTopProductsFromKey(dailyKey, limit);
    }

    /**
     * 3일 집계 랭킹 조회 (ZUNIONSTORE 활용)
     */
    public List<ProductRankingResponse> getWeeklyTopProducts(int limit) {
        LocalDate today = LocalDate.now(clock);
        String weeklyKey = WEEKLY_RANKING_KEY_PREFIX + today;

        // 3일간의 키 생성
        String day1Key = DAILY_RANKING_KEY_PREFIX + today;
        String day2Key = DAILY_RANKING_KEY_PREFIX + today.minusDays(1);
        String day3Key = DAILY_RANKING_KEY_PREFIX + today.minusDays(2);

        try {
            // ZUNIONSTORE로 3일 데이터 합산
            redisTemplate.opsForZSet().unionAndStore(day1Key,
                    List.of(day2Key, day3Key), weeklyKey);

            // 3일 집계 데이터 TTL 설정
            redisTemplate.expire(weeklyKey, Duration.ofDays(1));

            return getTopProductsFromKey(weeklyKey, limit);

        } catch (Exception e) {
            log.error("❌ 3일 집계 랭킹 조회 실패", e);
            // 실패 시 당일 랭킹으로 대체
            return getDailyTopProducts(limit);
        }
    }

    /**
     * Redis 키에서 TOP 상품 조회 후 DB 메타데이터와 결합
     * 
     * 메타데이터 분리 전략:
     * - 랭킹 계산 (Redis): 빠른 성능
     * - 상품 정보 (DB): 정확한 메타데이터
     */
    /**
     * 상위 N개 (동점 규칙: 판매 수량 내림차순, 같으면 상품 ID 숫자 오름차순, 동점은 같은 순위, 정확히 N개)
     *
     * Redis는 동점 멤버를 문자열로 비교한다("1" < "10" < "2" < … < "9"). ZREVRANGE가 이를 뒤집어,
     * 동점이면 9, 8, …, 2, 10, 1 순으로 나왔고 DB 집계(product_id ASC)와 순서가 달랐다(실측: 같은 4점인 상품 2·3의 순서가 두 API에서 반대).
     * 그래서 정렬은 앱에서 한다. N번째와 N+1번째가 동점이면 Redis가 문자열 순서로 하나만 고르므로,
     * N번째 점수 이상인 멤버를 모두 받아 숫자 순서로 다시 정렬한 뒤 자른다.
     */
    private List<ProductRankingResponse> getTopProductsFromKey(String key, int limit) {
        List<RankedProduct> ranked = topRankedProducts(key, limit);
        if (ranked.isEmpty()) {
            log.info("📊 랭킹 데이터 없음: key={}", key);
            return List.of();
        }

        Map<Long, ProductResponse> products = productService.getProductsByIds(
                ranked.stream().map(RankedProduct::productId).toList()).stream()
                .collect(Collectors.toMap(ProductResponse::id, product -> product));

        List<ProductRankingResponse> responses = new ArrayList<>();
        int rank = 0;
        Double previousScore = null;
        for (RankedProduct entry : ranked) {
            ProductResponse product = products.get(entry.productId());
            if (product == null) {
                log.warn("⚠️ 상품 정보 없음: productId={}", entry.productId());
                continue;
            }
            if (!entry.score().equals(previousScore)) {
                rank = responses.size() + 1; // 동점은 같은 순위, 다음 순위는 그 수만큼 건너뜀 (1, 2, 2, 4)
                previousScore = entry.score();
            }
            responses.add(ProductRankingResponse.of(rank, product.id(), product.name(), product.price(),
                    product.stockQuantity(), entry.score().longValue(), entry.score()));
        }
        return responses;
    }

    private List<RankedProduct> topRankedProducts(String key, int limit) {
        Set<ZSetOperations.TypedTuple<Object>> top = redisTemplate.opsForZSet().reverseRangeWithScores(key, 0, limit - 1);
        if (top == null || top.isEmpty()) {
            return List.of();
        }

        Set<ZSetOperations.TypedTuple<Object>> candidates = top;
        if (top.size() == limit) {
            // N번째 점수와 같은 멤버가 N개 밖에도 있을 수 있다 → 그 점수 이상을 모두 받는다
            double boundaryScore = top.stream().reduce((first, second) -> second).orElseThrow().getScore();
            candidates = redisTemplate.opsForZSet().reverseRangeByScoreWithScores(key, boundaryScore, Double.POSITIVE_INFINITY);
        }

        return candidates.stream()
                .map(tuple -> new RankedProduct(Long.parseLong(tuple.getValue().toString()), tuple.getScore()))
                .sorted(Comparator.comparing(RankedProduct::score).reversed().thenComparing(RankedProduct::productId))
                .limit(limit)
                .toList();
    }

    private record RankedProduct(Long productId, Double score) {
    }

    /**
     * 특정 상품의 현재 랭킹 조회
     */
    /**
     * 오늘 순위 (1부터, 동점은 같은 순위 = 나보다 판매 수량이 많은 상품 수 + 1)
     *
     * 과거에는 ZREVRANK라 동점이어도 멤버 문자열 순서에 따라 순위가 갈렸다.
     */
    public Long getProductRank(Long productId) {
        String dailyKey = DAILY_RANKING_KEY_PREFIX + LocalDate.now(clock);
        Double score = redisTemplate.opsForZSet().score(dailyKey, productId.toString());
        if (score == null) {
            return null;
        }
        Long higher = redisTemplate.opsForZSet().count(dailyKey, Math.nextUp(score), Double.POSITIVE_INFINITY);
        return (higher == null ? 0L : higher) + 1;
    }

    /**
     * 랭킹 데이터 초기화 (관리자 기능)
     */
    public void clearRankingData(LocalDate date) {
        String dailyKey = DAILY_RANKING_KEY_PREFIX + date;
        redisTemplate.delete(dailyKey);
        log.info("🗑️ 랭킹 데이터 초기화: date={}", date);
    }
}