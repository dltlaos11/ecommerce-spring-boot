package kr.hhplus.be.server.balance.infrastructure.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import kr.hhplus.be.server.balance.domain.UserBalance;

/**
 * Entity-Domain 통합 버전 JPA Repository
 */
public interface UserBalanceJpaRepository extends JpaRepository<UserBalance, Long> {

    /**
     * 사용자 ID로 잔액 조회
     */
    Optional<UserBalance> findByUserId(Long userId);

    /**
     * 잔액 원자적 차감: 잔액이 충분할 때만 줄이고, 바뀐 행 수를 반환한다 (1 = 성공, 0 = 잔액 부족 또는 잔액 없음)
     *
     * UPDATE는 스냅샷이 아니라 최신 커밋 값을 읽고(행 락 획득), 그 값으로 조건을 판단한다.
     * "조회 → 계산 → 저장"처럼 다른 트랜잭션의 차감을 덮어쓰는 일이 없다.
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE UserBalance ub SET ub.balance = ub.balance - :amount, ub.updatedAt = :now "
            + "WHERE ub.userId = :userId AND ub.balance >= :amount")
    int decreaseBalance(@Param("userId") Long userId,
            @Param("amount") BigDecimal amount,
            @Param("now") LocalDateTime now);

    /**
     * 잔액 원자적 증가: 증가 후 잔액이 한도 이하일 때만 늘린다 (1 = 성공, 0 = 한도 초과 또는 잔액 없음)
     */
    @Modifying(flushAutomatically = true)
    @Query("UPDATE UserBalance ub SET ub.balance = ub.balance + :amount, ub.updatedAt = :now "
            + "WHERE ub.userId = :userId AND ub.balance + :amount <= :maxBalance")
    int increaseBalance(@Param("userId") Long userId,
            @Param("amount") BigDecimal amount,
            @Param("maxBalance") BigDecimal maxBalance,
            @Param("now") LocalDateTime now);

    /**
     * 낙관적 락으로 사용자 잔액 조회
     * 🔒 @Version과 함께 사용하여 동시성 제어
     */
    @Lock(LockModeType.OPTIMISTIC)
    @Query("SELECT ub FROM UserBalance ub WHERE ub.userId = :userId")
    Optional<UserBalance> findByUserIdWithOptimisticLock(@Param("userId") Long userId);

    /**
     * 비관적 락으로 사용자 잔액 조회 (필요시 사용)
     * 🔒 SELECT FOR UPDATE
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT ub FROM UserBalance ub WHERE ub.userId = :userId")
    Optional<UserBalance> findByUserIdWithPessimisticLock(@Param("userId") Long userId);
}