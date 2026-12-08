package kr.hhplus.be.server.common.outbox;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Lob;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * 발행 대기 이벤트 (Outbox)
 *
 * 비즈니스 데이터와 같은 트랜잭션으로 저장된다. 같은 DB 안의 쓰기 두 개는 하나로 묶을 수 있으므로,
 * "주문은 저장됐는데 이벤트는 없는" 상태가 생기지 않는다. 실제 발행은 OutboxRelay가 나중에 한다.
 */
@Entity
@Table(name = "outbox_events",
        uniqueConstraints = @UniqueConstraint(name = "uk_outbox_events_event_id", columnNames = "event_id"),
        indexes = @Index(name = "idx_outbox_events_status_id", columnList = "status, id"))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OutboxEvent {

    public enum Status {
        PENDING, SENT
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "event_id", nullable = false, length = 64)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @Column(name = "event_class", nullable = false)
    private String eventClass;

    @Column(name = "aggregate_id", length = 100)
    private String aggregateId;

    @Lob
    @Column(name = "payload", nullable = false, columnDefinition = "longtext")
    private String payload;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "sent_at")
    private LocalDateTime sentAt;

    // 발행기가 이 시각까지 점유 중. 지나면 다른 발행기가 가져갈 수 있다 (OutboxRelay)
    @Column(name = "locked_until")
    private LocalDateTime lockedUntil;

    public OutboxEvent(String eventId, String eventType, String eventClass, String aggregateId, String payload) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.eventClass = eventClass;
        this.aggregateId = aggregateId;
        this.payload = payload;
        this.status = Status.PENDING;
        this.attempts = 0;
        this.createdAt = LocalDateTime.now();
    }
}
