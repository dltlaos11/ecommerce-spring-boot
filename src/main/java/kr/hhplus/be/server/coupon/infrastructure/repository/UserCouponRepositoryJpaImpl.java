package kr.hhplus.be.server.coupon.infrastructure.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * ✅ 현업 방식: Repository 구현체 분리
 * Entity-Domain 통합으로 변환 로직 없음
 */
@Slf4j
@Repository
@RequiredArgsConstructor
@Transactional
public class UserCouponRepositoryJpaImpl implements UserCouponRepository {

    private final UserCouponJpaRepository jpaRepository;

    @PersistenceContext
    private EntityManager entityManager;

    @Override
    @Transactional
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
    @Transactional(readOnly = true)
    public Optional<UserCoupon> findById(Long id) {
        return jpaRepository.findById(id);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserCoupon> findByUserId(Long userId) {
        return jpaRepository.findByUserId(userId);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<UserCoupon> findByUserIdAndCouponId(Long userId, Long couponId) {
        return jpaRepository.findByUserIdAndCouponId(userId, couponId);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsByUserIdAndCouponId(Long userId, Long couponId) {
        return jpaRepository.existsByUserIdAndCouponId(userId, couponId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserCoupon> findAvailableCouponsByUserId(Long userId) {
        return jpaRepository.findAvailableCouponsByUserId(userId);
    }

    @Override
    @Transactional
    public UserCoupon save(UserCoupon userCoupon) {
        log.debug("💾 사용자 쿠폰 저장: userId = {}, couponId = {}, status = {}",
                userCoupon.getUserId(), userCoupon.getCouponId(), userCoupon.getStatus());

        // saveAndFlush: 유니크 제약(userId, couponId) 위반을 커밋 시점이 아닌 저장 시점에 감지
        // → Service 레이어의 DataIntegrityViolationException catch(2차 방어)가 동작하도록 보장
        return jpaRepository.saveAndFlush(userCoupon);
    }

    @Override
    @Transactional
    public void delete(UserCoupon userCoupon) {
        jpaRepository.delete(userCoupon);
        log.debug("🗑️ 사용자 쿠폰 삭제: id = {}", userCoupon.getId());
    }

    @Override
    @Transactional
    public void deleteById(Long id) {
        jpaRepository.deleteById(id);
        log.debug("🗑️ 사용자 쿠폰 삭제: id = {}", id);
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserCoupon> findAll() {
        return jpaRepository.findAll();
    }
}