package kr.hhplus.be.server.coupon.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import jakarta.persistence.EntityManager;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Repository 구현체 분리
 * Entity-Domain 통합으로 변환 로직 없음
 * N+1 문제 해결을 위한 배치 조회 메서드 추가
 *
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class CouponRepositoryJpaImpl implements CouponRepository {

    private final CouponJpaRepository jpaRepository;

    private final EntityManager entityManager;

    @Override
    public boolean increaseIssuedQuantity(Long couponId) {
        if (jpaRepository.increaseIssuedQuantity(couponId, LocalDateTime.now()) == 0) {
            return false;
        }
        // 벌크 UPDATE는 영속성 컨텍스트를 거치지 않으므로, 이미 읽어 둔 쿠폰을 DB 값으로 맞춘다
        Coupon coupon = entityManager.find(Coupon.class, couponId);
        if (coupon != null) {
            entityManager.refresh(coupon);
        }
        return true;
    }

    @Override
    public Optional<Coupon> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public List<Coupon> findAll() {
        return jpaRepository.findAll();
    }

    @Override
    public List<Coupon> findAllById(Iterable<Long> ids) {
        return jpaRepository.findAllById(ids);
    }

    @Override
    public List<Coupon> findAvailableCoupons() {
        return jpaRepository.findAvailableCoupons(LocalDateTime.now());
    }

    @Override
    public Coupon save(Coupon coupon) {
        log.debug("쿠폰 저장: name = {}, type = {}, quantity = {}/{}",
                coupon.getName(), coupon.getDiscountType(),
                coupon.getIssuedQuantity(), coupon.getTotalQuantity());

        return jpaRepository.save(coupon);
    }

    @Override
    public void delete(Coupon coupon) {
        jpaRepository.delete(coupon);
        log.debug("쿠폰 삭제: id = {}", coupon.getId());
    }

    @Override
    public void deleteById(Long id) {
        jpaRepository.deleteById(id);
        log.debug("쿠폰 삭제: id = {}", id);
    }

    // 비관적 락 메서드 제거 - 분산락으로 대체
}