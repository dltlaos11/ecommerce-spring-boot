package kr.hhplus.be.server.common.event;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Spring ApplicationEvent 기반 이벤트 발행 구현체
 * 
 * 현재 구현 (학습 목적):
 * - Spring의 ApplicationEventPublisher 활용
 * - @TransactionalEventListener(AFTER_COMMIT) 사용
 * 
 * 미래 구현으로 KafkaEventPublisher로 교체 가능
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SpringEventPublisher implements EventPublisher {

    private final ApplicationEventPublisher applicationEventPublisher;

    @Override
    public void publishEvent(DomainEvent event) {
        log.info("🎯 이벤트 발행: type={}, eventId={}, aggregateId={}",
                event.getEventType(), event.getEventId(), event.getAggregateId());

        applicationEventPublisher.publishEvent(event);
    }
}
