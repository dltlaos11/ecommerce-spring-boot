package kr.hhplus.be.server.balance.infrastructure.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Repository;

import kr.hhplus.be.server.balance.domain.BalanceHistory; //  통합된 Entity+Domain
import kr.hhplus.be.server.balance.repository.BalanceHistoryRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Entity-Domain 통합 버전 Infrastructure 구현체
 *
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class BalanceHistoryRepositoryJpaImpl implements BalanceHistoryRepository {

    private final BalanceHistoryJpaRepository jpaRepository;

    @Override
    public BalanceHistory save(BalanceHistory history) {
        log.debug("📝 잔액 이력 저장: userId = {}, type = {}, amount = {}",
                history.getUserId(), history.getTransactionType(), history.getAmount());

        // 변환 로직 없이 직접 저장
        return jpaRepository.save(history);
    }

    @Override
    public List<BalanceHistory> findByUserIdOrderByCreatedAtDesc(Long userId) {
        return jpaRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Override
    public List<BalanceHistory> findRecentHistoriesByUserId(Long userId, int limit) {
        PageRequest pageRequest = PageRequest.of(0, limit);
        return jpaRepository.findRecentHistoriesByUserId(userId, pageRequest);
    }

    @Override
    public List<BalanceHistory> findByUserIdAndTransactionType(Long userId,
            BalanceHistory.TransactionType transactionType) {
        return jpaRepository.findByUserIdAndTransactionTypeOrderByCreatedAtDesc(userId, transactionType);
    }

    @Override
    public Optional<BalanceHistory> findByTransactionId(String transactionId) {
        return jpaRepository.findByTransactionId(transactionId);
    }

    @Override
    public Optional<BalanceHistory> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public List<BalanceHistory> findAll() {
        return jpaRepository.findAll();
    }
}