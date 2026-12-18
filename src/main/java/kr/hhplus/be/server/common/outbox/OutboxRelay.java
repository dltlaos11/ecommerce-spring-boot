package kr.hhplus.be.server.common.outbox;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.ObjectMapper;

import kr.hhplus.be.server.common.event.DomainEvent;
import kr.hhplus.be.server.common.event.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Outbox 발행기: PENDING 이벤트를 Kafka로 보내고 SENT로 바꾼다.
 *
 * Kafka 전송은 트랜잭션 밖에서 한다. 과거에는 행을 잠근 트랜잭션 안에서 전송해, 전송을 기다리는 동안
 * (최대 max.block.ms 3초) DB 커넥션과 행 잠금을 쥐고 있었다. 지금은 세 단계 모두 짧은 트랜잭션이다.
 *   1. 점유: PENDING을 SKIP LOCKED로 잡아 locked_until을 기록하고 바로 커밋
 *   2. 전송: 트랜잭션 없이 Kafka로
 *   3. 기록: 성공은 SENT, 실패는 시도 횟수 기록 후 점유 해제
 *
 * 최소 한 번이다. 전송 직후 SENT 기록 전에 죽으면, 점유가 만료된 뒤 같은 이벤트를 다시 보낸다.
 * 그래서 컨슈머 멱등성(데이터 플랫폼 컨슈머의 eventId 기록)과 함께 써야 한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    static final int BATCH_SIZE = 100;

    // 한 묶음 전송이 끝나기에 충분한 시간. 발행기가 죽으면 이 시간이 지난 뒤 다른 발행기가 가져간다.
    static final Duration LEASE = Duration.ofSeconds(30);

    private final OutboxEventRepository outboxEventRepository;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate transactionTemplate;

    /**
     * 한 묶음을 발행한다.
     *
     * 발행이 하나라도 실패하면 그 묶음은 거기서 멈춘다. 실패 원인은 대개 Kafka 장애라 나머지도 실패할 텐데,
     * 건마다 전송 대기 시간(3초)을 다 기다리면 100건에 5분이 걸린다. 남은 이벤트는 점유를 풀어 다음 주기에 다시 시도한다.
     *
     * @return 이번에 발행한 건수
     */
    public int relayBatch() {
        List<OutboxEvent> claimed = transactionTemplate.execute(status -> claim());
        if (claimed == null || claimed.isEmpty()) {
            return 0;
        }

        List<Long> sentIds = new ArrayList<>();
        for (int i = 0; i < claimed.size(); i++) {
            OutboxEvent outboxEvent = claimed.get(i);
            try {
                eventPublisher.publishEvent(restore(outboxEvent));
                sentIds.add(outboxEvent.getId());
            } catch (Exception e) {
                List<Long> untried = claimed.subList(i + 1, claimed.size()).stream().map(OutboxEvent::getId).toList();
                log.warn("Outbox 발행 실패, 다음 주기에 재시도: eventId={}, attempts={}, 남은 묶음={}건",
                        outboxEvent.getEventId(), outboxEvent.getAttempts() + 1, untried.size(), e);
                recordFailure(outboxEvent.getId(), e.getMessage(), untried);
                break;
            }
        }

        if (!sentIds.isEmpty()) {
            transactionTemplate.executeWithoutResult(status ->
                    outboxEventRepository.markSent(sentIds, LocalDateTime.now()));
            log.info("📤 Outbox 발행: {}건", sentIds.size());
        }
        return sentIds.size();
    }

    /**
     * 발행이 끝난 행을 정리한다.
     */
    public int deleteSentBefore(LocalDateTime before) {
        Integer deleted = transactionTemplate.execute(status ->
                outboxEventRepository.deleteByStatusAndSentAtBefore(OutboxEvent.Status.SENT, before));
        return deleted == null ? 0 : deleted;
    }

    private List<OutboxEvent> claim() {
        LocalDateTime now = LocalDateTime.now();
        List<OutboxEvent> batch = outboxEventRepository.lockPendingBatch(now, BATCH_SIZE);
        if (!batch.isEmpty()) {
            outboxEventRepository.lease(batch.stream().map(OutboxEvent::getId).toList(), now.plus(LEASE));
        }
        return batch;
    }

    private void recordFailure(Long failedId, String error, List<Long> untriedIds) {
        String trimmed = error == null ? null : error.substring(0, Math.min(error.length(), 500));
        transactionTemplate.executeWithoutResult(status -> {
            outboxEventRepository.markFailedAttempt(failedId, trimmed);
            if (!untriedIds.isEmpty()) {
                outboxEventRepository.release(untriedIds);
            }
        });
    }

    private DomainEvent restore(OutboxEvent outboxEvent) throws Exception {
        Class<?> type = Class.forName(outboxEvent.getEventClass());
        if (!DomainEvent.class.isAssignableFrom(type)) {
            throw new IllegalStateException("DomainEvent가 아닌 타입: " + outboxEvent.getEventClass());
        }
        return (DomainEvent) objectMapper.readValue(outboxEvent.getPayload(), type);
    }
}
