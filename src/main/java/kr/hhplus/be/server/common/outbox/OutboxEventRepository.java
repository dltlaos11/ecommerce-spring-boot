package kr.hhplus.be.server.common.outbox;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * 발행할 이벤트를 오래된 순으로 잠그며 가져온다.
     *
     * SKIP LOCKED: 앱이 여러 대일 때 다른 발행기가 이미 잡은 행은 건너뛴다.
     * 같은 이벤트를 두 발행기가 동시에 보내는 일을 막는다 (잠금은 트랜잭션이 끝날 때 풀린다).
     */
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE status = 'PENDING'
            ORDER BY id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> lockPendingBatch(@Param("limit") int limit);

    long countByStatus(OutboxEvent.Status status);

    @Modifying
    @Query("DELETE FROM OutboxEvent o WHERE o.status = :status AND o.sentAt < :before")
    int deleteByStatusAndSentAtBefore(@Param("status") OutboxEvent.Status status,
            @Param("before") LocalDateTime before);
}
