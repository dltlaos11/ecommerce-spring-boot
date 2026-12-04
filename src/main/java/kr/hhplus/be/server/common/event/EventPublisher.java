package kr.hhplus.be.server.common.event;

/**
 * 이벤트 발행 추상화 인터페이스
 * 
 * 멘토링 핵심 인사이트:
 * - ApplicationEvent에서 Kafka로 "갈아끼우기" 가능한 구조
 * - 구현체만 교체하면 되는 추상화
 * 
 * 커밋 후 발행 보장이 필요한 이벤트는 이 인터페이스로 바로 보내지 않고 Outbox에 기록한다
 * (OutboxEventRecorder → OutboxRelay가 이 인터페이스로 발행).
 * 과거의 publishEventAfterCommit(커밋 후 @Async 발행)는 커밋과 발행 사이 장애에 이벤트를 잃어 제거했다.
 */
public interface EventPublisher {
    
    /**
     * 즉시 이벤트 발행
     * 현재 트랜잭션과 관계없이 즉시 발행
     * 
     * @param event 발행할 도메인 이벤트
     */
    void publishEvent(DomainEvent event);
}