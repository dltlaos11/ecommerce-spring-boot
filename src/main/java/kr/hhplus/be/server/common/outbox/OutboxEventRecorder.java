package kr.hhplus.be.server.common.outbox;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import kr.hhplus.be.server.common.event.DomainEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 이벤트를 Outbox에 기록한다 (발행 보장이 필요한 이벤트용).
 *
 * 반드시 비즈니스 데이터를 쓰는 트랜잭션 안에서 호출해야 한다(MANDATORY). 트랜잭션 밖에서 부르면
 * 비즈니스 데이터와 따로 커밋되어 Outbox를 쓰는 의미가 없으므로 예외로 알린다.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OutboxEventRecorder {

    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    @Transactional(propagation = Propagation.MANDATORY)
    public void record(DomainEvent event) {
        try {
            outboxEventRepository.save(new OutboxEvent(
                    event.getEventId(),
                    event.getEventType(),
                    event.getClass().getName(),
                    event.getAggregateId(),
                    objectMapper.writeValueAsString(event)));
            log.debug("📥 Outbox 기록: type={}, eventId={}", event.getEventType(), event.getEventId());
        } catch (JsonProcessingException e) {
            // 직렬화 실패는 코드 버그다. 주문까지 롤백해 이벤트 없는 주문이 생기지 않게 한다.
            throw new IllegalStateException("Outbox 이벤트 직렬화 실패: " + event.getEventId(), e);
        }
    }
}
