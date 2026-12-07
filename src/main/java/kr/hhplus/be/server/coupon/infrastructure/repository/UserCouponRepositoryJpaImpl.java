package kr.hhplus.be.server.coupon.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;

import jakarta.persistence.EntityManager;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * ✅ 현업 방식: Repository 구현체 분리
 * Entity-Domain 통합으로 변환 로직 없음
 *
 * 트랜잭션은 호출하는 UseCase/Service가 연다. 이 클래스는 트랜잭션을 선언하지 않는다.
 * 과거에는 메서드마다 @Transactional이 있어, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작했다.
 * 이제 원자적 UPDATE(@Modifying)는 트랜잭션 밖에서 부르면 TransactionRequiredException으로 실패한다.
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class UserCouponRepositoryJpaImpl implements UserCouponRepository {

    private final UserCouponJpaRepository jpaRepository;

    private final EntityManager entityManager;

    @Override
    public boolean markUsed(Long userId, Long couponId) {
        int updated = jpaRepository.markUsed(userId, couponId,
                UserCoupon.CouponStatus.USED, UserCoupon.CouponStatus.AVAILABLE, LocalDateTime.now());
        if (updated == 0) {
            return false;
        }
        // 벌크 UPDATE는 영속성 컨텍스트를 거치지 않으므로, 이미 읽어 둔 보유 쿠폰을 DB 값으로 맞춘다
        jpaRepository.findByUserIdAndCouponId(userId, couponId).ifPresent(entityManager::refresh);
        return true;
    }

    @Override
    public Optional<UserCoupon> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    public List<UserCoupon> findByUserId(Long userId) {
        return jpaRepository.findByUserId(userId);
    }

    @Override
    public Optional<UserCoupon> findByUserIdAndCouponId(Long userId, Long couponId) {
        return jpaRepository.findByUserIdAndCouponId(userId, couponId);
    }

    @Override
    public boolean existsByUserIdAndCouponId(Long userId, Long couponId) {
        return jpaRepository.existsByUserIdAndCouponId(userId, couponId);
    }

    @Override
    public List<UserCoupon> findAvailableCouponsByUserId(Long userId) {
        return jpaRepository.findAvailableCouponsByUserId(userId);
    }

    @Override
    public UserCoupon save(UserCoupon userCoupon) {
        log.debug("💾 사용자 쿠폰 저장: userId = {}, couponId = {}, status = {}",
                userCoupon.getUserId(), userCoupon.getCouponId(), userCoupon.getStatus());

        // saveAndFlush: 유니크 제약(userId, couponId) 위반을 커밋 시점이 아닌 저장 시점에 감지
        // → Service 레이어의 DataIntegrityViolationException catch(2차 방어)가 동작하도록 보장
        return jpaRepository.saveAndFlush(userCoupon);
    }

    @Override
    public void delete(UserCoupon userCoupon) {
        jpaRepository.delete(userCoupon);
        log.debug("🗑️ 사용자 쿠폰 삭제: id = {}", userCoupon.getId());
    }

    @Override
    public void deleteById(Long id) {
        jpaRepository.deleteById(id);
        log.debug("🗑️ 사용자 쿠폰 삭제: id = {}", id);
    }

    @Override
    public List<UserCoupon> findAll() {
        return jpaRepository.findAll();
    }
}