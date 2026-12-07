package kr.hhplus.be.server.order.infrastructure.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import kr.hhplus.be.server.order.domain.Payment;
import kr.hhplus.be.server.order.repository.PaymentRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Repository 구현체 분리
 * Entity-Domain 통합으로 변환 로직 없음
 *
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class PaymentRepositoryJpaImpl implements PaymentRepository {

    private final PaymentJpaRepository jpaRepository;

    @Override
    public Optional<Payment> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public Optional<Payment> findByOrderId(Long orderId) {
        return jpaRepository.findByOrderId(orderId);
    }

    @Override
    public List<Payment> findByUserIdOrderByCreatedAtDesc(Long userId) {
        return jpaRepository.findByUserIdOrderByCreatedAtDesc(userId);
    }

    @Override
    public Payment save(Payment payment) {
        log.debug("💾 결제 정보 저장: orderId = {}, amount = {}",
                payment.getOrderId(), payment.getAmount());

        // 변환 로직 없이 직접 저장
        return jpaRepository.save(payment);
    }

    @Override
    public void delete(Payment payment) {
        jpaRepository.delete(payment);
        log.debug("🗑️ 결제 정보 삭제: id = {}", payment.getId());
    }

    @Override
    public void deleteById(Long id) {
        jpaRepository.deleteById(id);
        log.debug("🗑️ 결제 정보 삭제: id = {}", id);
    }

    @Override
    public List<Payment> findByStatus(Payment.PaymentStatus status) {
        return jpaRepository.findByStatus(status);
    }

    @Override
    public List<Payment> findByPaymentMethod(Payment.PaymentMethod paymentMethod) {
        return jpaRepository.findByPaymentMethod(paymentMethod);
    }

    @Override
    public List<Payment> findAll() {
        return jpaRepository.findAll();
    }
}