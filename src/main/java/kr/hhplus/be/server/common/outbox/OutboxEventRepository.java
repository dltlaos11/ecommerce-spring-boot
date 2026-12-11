package kr.hhplus.be.server.common.outbox;

import java.time.LocalDateTime;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * 발행할 이벤트를 오래된 순으로 잠그며 가져온다 (점유 전 단계, 짧은 트랜잭션 안에서 호출).
     *
     * SKIP LOCKED: 앱이 여러 대일 때 다른 발행기가 지금 점유 중인 행은 건너뛴다.
     * 점유 시각이 지난 행(발행기가 죽은 경우)은 다시 대상이 된다.
     */
    @Query(value = """
            SELECT * FROM outbox_events
            WHERE status = 'PENDING' AND (locked_until IS NULL OR locked_until < :now)
            ORDER BY id
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> lockPendingBatch(@Param("now") LocalDateTime now, @Param("limit") int limit);

    @Modifying
    @Query("UPDATE OutboxEvent o SET o.lockedUntil = :until WHERE o.id IN :ids")
    int lease(@Param("ids") List<Long> ids, @Param("until") LocalDateTime until);

    @Modifying
    @Query("""
            UPDATE OutboxEvent o
            SET o.status = kr.hhplus.be.server.common.outbox.OutboxEvent.Status.SENT,
                o.sentAt = :now, o.attempts = o.attempts + 1, o.lastError = null, o.lockedUntil = null
            WHERE o.id IN :ids
            """)
    int markSent(@Param("ids") List<Long> ids, @Param("now") LocalDateTime now);

    @Modifying
    @Query("""
            UPDATE OutboxEvent o
            SET o.attempts = o.attempts + 1, o.lastError = :error, o.lockedUntil = null
            WHERE o.id = :id
            """)
    int markFailedAttempt(@Param("id") Long id, @Param("error") String error);

    @Modifying
    @Query("UPDATE OutboxEvent o SET o.lockedUntil = null WHERE o.id IN :ids")
    int release(@Param("ids") List<Long> ids);

    long countByStatus(OutboxEvent.Status status);

    @Modifying
    @Query("DELETE FROM OutboxEvent o WHERE o.status = :status AND o.sentAt < :before")
    int deleteByStatusAndSentAtBefore(@Param("status") OutboxEvent.Status status,
            @Param("before") LocalDateTime before);
}
