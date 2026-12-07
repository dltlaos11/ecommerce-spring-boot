package kr.hhplus.be.server.balance.infrastructure.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import jakarta.persistence.EntityManager;
import kr.hhplus.be.server.balance.domain.UserBalance; //  통합된 Entity+Domain
import kr.hhplus.be.server.balance.repository.UserBalanceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Entity-Domain 통합 버전 Infrastructure 구현체
 * 
 * 핵심 변화:
 * - Entity ↔ Domain 변환 로직 제거
 * - JPA Repository에 직접 위임
 * - 코드 대폭 단순화
 *
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class UserBalanceRepositoryJpaImpl implements UserBalanceRepository {

    private final UserBalanceJpaRepository jpaRepository;

    private final EntityManager entityManager;

    @Override
    public Optional<UserBalance> decreaseBalance(Long userId, BigDecimal amount) {
        if (jpaRepository.decreaseBalance(userId, amount, LocalDateTime.now()) == 0) {
            return Optional.empty();
        }
        return reloaded(userId);
    }

    @Override
    public Optional<UserBalance> increaseBalance(Long userId, BigDecimal amount, BigDecimal maxBalance) {
        if (jpaRepository.increaseBalance(userId, amount, maxBalance, LocalDateTime.now()) == 0) {
            return Optional.empty();
        }
        return reloaded(userId);
    }

    /**
     * 벌크 UPDATE는 영속성 컨텍스트를 거치지 않으므로, 같은 트랜잭션에서 이미 읽어 둔 엔티티는
     * 바뀌기 전 잔액을 들고 있다. DB 값으로 다시 맞춰서 반환한다.
     */
    private Optional<UserBalance> reloaded(Long userId) {
        Optional<UserBalance> userBalance = jpaRepository.findByUserId(userId);
        userBalance.ifPresent(entityManager::refresh);
        return userBalance;
    }

    @Override
    public Optional<UserBalance> findByUserId(Long userId) {
        log.debug("💰 사용자 잔액 조회: userId = {}", userId);
        return jpaRepository.findByUserId(userId);
    }

    @Override
    public UserBalance save(UserBalance userBalance) {
        log.debug("💾 사용자 잔액 저장: userId = {}, balance = {}",
                userBalance.getUserId(), userBalance.getBalance());

        // 변환 로직 없이 직접 저장
        return jpaRepository.save(userBalance);
    }

    @Override
    public Optional<UserBalance> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public List<UserBalance> findAll() {
        return jpaRepository.findAll();
    }

    @Override
    public void delete(UserBalance userBalance) {
        jpaRepository.delete(userBalance);
        log.debug("🗑️ 사용자 잔액 삭제: id = {}", userBalance.getId());
    }

    // saveWithHistory / deductBalanceWithTransaction 제거
    // - 비즈니스 단위의 트랜잭션은 BalanceService에서 @Transactional로 관리
}
