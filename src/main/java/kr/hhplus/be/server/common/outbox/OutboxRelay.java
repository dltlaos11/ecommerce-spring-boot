package kr.hhplus.be.server.common.outbox;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.databind.ObjectMapper;

import kr.hhplus.be.server.common.event.DomainEvent;
import kr.hhplus.be.server.common.event.EventPublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Outbox 발행기: PENDING 이벤트를 Kafka로 보내고 SENT로 바꾼다.
 *
 * 최소 한 번이다. Kafka에 보낸 직후 SENT로 바꾸기 전에 죽으면 다음 주기에 같은 이벤트를 다시 보낸다.
 * 그래서 컨슈머 멱등성(데이터 플랫폼 컨슈머의 eventId 기록)과 함께 써야 한다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxRelay {

    static final int BATCH_SIZE = 100;

    private final OutboxEventRepository outboxEventRepository;
    private final EventPublisher eventPublisher;
    private final ObjectMapper objectMapper;

    /**
     * 한 묶음을 발행한다.
     *
     * 발행이 하나라도 실패하면 그 묶음은 거기서 멈춘다. 실패 원인은 대개 Kafka 장애라 나머지도 실패할 텐데,
     * 건마다 전송 대기 시간(max.block.ms 3초)을 다 기다리면 100건에 5분이 걸린다.
     * 멈춘 이벤트와 그 뒤 이벤트는 PENDING으로 남아 다음 주기에 순서대로 다시 시도된다.
     *
     * @return 이번에 발행한 건수
     */
    @Transactional
    public int relayBatch() {
        List<OutboxEvent> batch = outboxEventRepository.lockPendingBatch(BATCH_SIZE);
        int sent = 0;
        for (OutboxEvent outboxEvent : batch) {
            try {
                eventPublisher.publishEvent(restore(outboxEvent));
                outboxEvent.markSent();
                sent++;
            } catch (Exception e) {
                outboxEvent.markFailedAttempt(e.getMessage());
                log.warn("Outbox 발행 실패, 다음 주기에 재시도: eventId={}, attempts={}, 남은 묶음={}건",
                        outboxEvent.getEventId(), outboxEvent.getAttempts(), batch.size() - sent - 1, e);
                break;
            }
        }
        if (sent > 0) {
            log.info("📤 Outbox 발행: {}건", sent);
        }
        return sent;
    }

    /**
     * 발행이 끝난 행을 정리한다.
     */
    @Transactional
    public int deleteSentBefore(LocalDateTime before) {
        return outboxEventRepository.deleteByStatusAndSentAtBefore(OutboxEvent.Status.SENT, before);
    }

    private DomainEvent restore(OutboxEvent outboxEvent) throws Exception {
        Class<?> type = Class.forName(outboxEvent.getEventClass());
        if (!DomainEvent.class.isAssignableFrom(type)) {
            throw new IllegalStateException("DomainEvent가 아닌 타입: " + outboxEvent.getEventClass());
        }
        return (DomainEvent) objectMapper.readValue(outboxEvent.getPayload(), type);
    }
}
