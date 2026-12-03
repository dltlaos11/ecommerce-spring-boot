package kr.hhplus.be.server.coupon.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.coupon.domain.Coupon;
import kr.hhplus.be.server.coupon.domain.UserCoupon;
import kr.hhplus.be.server.coupon.dto.AsyncIssueResult;
import kr.hhplus.be.server.coupon.dto.AvailableCouponResponse;
import kr.hhplus.be.server.coupon.dto.CouponValidationResponse;
import kr.hhplus.be.server.coupon.dto.IssuedCouponResponse;
import kr.hhplus.be.server.coupon.dto.UserCouponResponse;
import kr.hhplus.be.server.coupon.exception.CouponAlreadyIssuedException;
import kr.hhplus.be.server.coupon.exception.CouponNotFoundException;
import kr.hhplus.be.server.coupon.repository.CouponRepository;
import kr.hhplus.be.server.coupon.repository.UserCouponRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 동시성 제어: 비관적 락 + 유니크 제약 이중 방어
@Slf4j
@Service
@RequiredArgsConstructor
public class CouponService {

        private final CouponRepository couponRepository;
        private final UserCouponRepository userCouponRepository;

        public List<AvailableCouponResponse> getAvailableCoupons() {
                List<Coupon> availableCoupons = couponRepository.findAvailableCoupons();
                return availableCoupons.stream()
                                .map(this::convertToAvailableResponse)
                                .toList();
        }

        /**
         * 분산락 기반 쿠폰 발급
         *
         * 트랜잭션 경계: 쿠폰 수량 증가 + 사용자 쿠폰 저장이 하나의 원자적 단위
         * 실행 순서: 분산락 획득(UseCase 프록시) → 트랜잭션 시작(여기) → 커밋 → 락 해제
         */
        @Transactional
        public IssuedCouponResponse issueCoupon(Long couponId, Long userId) {
                return processIssueCoupon(couponId, userId);
        }

        /**
         * 비동기 발급 확정 (Kafka 컨슈머 전용)
         *
         * Redis 선착순 판정을 통과한 요청을 DB에 확정한다. 만료 같은 요청 단위 검증은 API 단계에서 끝났다.
         * 발급 수량 증가와 사용자 쿠폰 저장은 동기 발급과 같은 쿼리를 써서, 두 경로가 같은 총량을 지킨다.
         *
         * 동시에 재전달된 메시지가 둘 다 중복 조회를 통과하면, 늦게 INSERT한 쪽이 유니크 제약에 걸려
         * DataIntegrityViolationException이 그대로 전파된다(트랜잭션은 롤백되어 수량 증가도 취소된다).
         * 트랜잭션 안에서는 이 예외를 정상 결과로 바꿀 수 없으므로(롤백 전용 표시) 호출자가 트랜잭션 밖에서 해석한다.
         */
        @Transactional
        public AsyncIssueResult confirmAsyncIssue(Long couponId, Long userId) {
                Optional<UserCoupon> existing = userCouponRepository.findByUserIdAndCouponId(userId, couponId);
                if (existing.isPresent()) {
                        return AsyncIssueResult.alreadyIssued(existing.get().getId());
                }

                // Redis 판정은 통과했지만 DB 기준으로 소진된 경우 (Redis 재고가 실제보다 많았던 경우)
                if (!couponRepository.increaseIssuedQuantity(couponId)) {
                        return AsyncIssueResult.exhausted();
                }

                UserCoupon saved = userCouponRepository.save(new UserCoupon(userId, couponId));
                return AsyncIssueResult.issued(saved.getId());
        }

        /**
         * 트랜잭션 범위에서 쿠폰 발급 처리
         */
        private IssuedCouponResponse processIssueCoupon(Long couponId, Long userId) {
                try {
                        // 분산락 범위에서 최신 쿠폰 상태 조회
                        Coupon coupon = couponRepository.findById(couponId)
                                        .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

                        log.debug("쿠폰 발급 시작: couponId = {}, userId = {}, 현재 발급량 = {}/{}",
                                        couponId, userId, coupon.getIssuedQuantity(), coupon.getTotalQuantity());

                        // 쿠폰 소진 여부 검증
                        if (coupon.isExhausted()) {
                                log.warn("쿠폰 소진: couponId = {}, 발급량 = {}/{}",
                                                couponId, coupon.getIssuedQuantity(), coupon.getTotalQuantity());
                                throw new kr.hhplus.be.server.coupon.exception.CouponExhaustedException(
                                                ErrorCode.COUPON_EXHAUSTED);
                        }

                        // 쿠폰 만료 여부 검증
                        if (coupon.isExpired()) {
                                log.warn("쿠폰 만료: couponId = {}", couponId);
                                throw new kr.hhplus.be.server.coupon.exception.CouponExpiredException(
                                                ErrorCode.COUPON_EXPIRED);
                        }

                        // 중복 발급 검증
                        boolean alreadyIssued = userCouponRepository.findByUserIdAndCouponId(userId, couponId)
                                        .isPresent();

                        if (alreadyIssued) {
                                log.warn("이미 발급된 쿠폰: userId = {}, couponId = {}", userId, couponId);
                                throw new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED);
                        }

                        // 발급 수량 원자적 증가 (총량 미만일 때만). 비동기 발급(컨슈머)도 같은 쿼리를 쓴다.
                        // 위의 isExhausted 확인은 빠른 거절용이고, 최종 판정은 이 UPDATE의 결과다.
                        if (!couponRepository.increaseIssuedQuantity(couponId)) {
                                log.warn("쿠폰 소진(원자적 판정): couponId = {}", couponId);
                                throw new kr.hhplus.be.server.coupon.exception.CouponExhaustedException(
                                                ErrorCode.COUPON_EXHAUSTED);
                        }
                        Coupon savedCoupon = coupon;

                        UserCoupon userCoupon = new UserCoupon(userId, couponId);
                        UserCoupon savedUserCoupon = userCouponRepository.save(userCoupon);

                        log.debug("쿠폰 발급 완료: userId = {}, couponId = {}, 발급량 = {}/{}",
                                        userId, couponId, savedCoupon.getIssuedQuantity(),
                                        savedCoupon.getTotalQuantity());

                        return convertToIssuedResponse(savedUserCoupon, savedCoupon);

                } catch (DataIntegrityViolationException e) {
                        log.warn("DB 제약 위반 - 중복 발급: userId = {}, couponId = {}", userId, couponId);
                        throw new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED);
                }
        }

        /**
         * 선착순 쿠폰 발급 (분산락 기반)
         */
        public IssuedCouponResponse issueFirstComeCoupon(Long couponId, Long userId) {
                try {
                        Coupon coupon = couponRepository.findById(couponId)
                                        .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

                        if (coupon.isExhausted()) {
                                log.warn("선착순 쿠폰 소진: couponId = {}, 발급량 = {}/{}",
                                                couponId, coupon.getIssuedQuantity(), coupon.getTotalQuantity());
                                throw new kr.hhplus.be.server.coupon.exception.CouponExhaustedException(
                                                ErrorCode.COUPON_EXHAUSTED);
                        }

                        if (coupon.isExpired()) {
                                log.warn("선착순 쿠폰 만료: couponId = {}", couponId);
                                throw new kr.hhplus.be.server.coupon.exception.CouponExpiredException(
                                                ErrorCode.COUPON_EXPIRED);
                        }

                        if (userCouponRepository.findByUserIdAndCouponId(userId, couponId).isPresent()) {
                                log.warn("선착순 쿠폰 중복 발급: userId = {}, couponId = {}", userId, couponId);
                                throw new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED);
                        }

                        coupon.issue();
                        Coupon savedCoupon = couponRepository.save(coupon);

                        UserCoupon userCoupon = new UserCoupon(userId, couponId);
                        UserCoupon savedUserCoupon = userCouponRepository.save(userCoupon);

                        return convertToIssuedResponse(savedUserCoupon, savedCoupon);

                } catch (DataIntegrityViolationException e) {
                        log.warn("DB 제약 위반 - 중복 발급: userId = {}, couponId = {}", userId, couponId);
                        throw new CouponAlreadyIssuedException(ErrorCode.COUPON_ALREADY_ISSUED);
                }
        }

        /**
         * 사용자 보유 쿠폰 목록 조회 - N+1 문제 해결
         */
        public List<UserCouponResponse> getUserCoupons(Long userId) {
                List<UserCoupon> userCoupons = userCouponRepository.findByUserId(userId);

                // N+1 문제 해결: 필요한 쿠폰 ID들을 한 번에 조회
                Set<Long> couponIds = userCoupons.stream()
                                .map(UserCoupon::getCouponId)
                                .collect(Collectors.toSet());

                Map<Long, Coupon> couponMap = couponRepository.findAllById(couponIds).stream()
                                .collect(Collectors.toMap(Coupon::getId, coupon -> coupon));

                return userCoupons.stream()
                                .map(userCoupon -> {
                                        Coupon coupon = couponMap.get(userCoupon.getCouponId());
                                        return convertToUserCouponResponse(userCoupon, coupon);
                                })
                                .toList();
        }

        /**
         * 사용자의 사용 가능한 쿠폰 목록 조회 - N+1 문제 해결
         */
        public List<UserCouponResponse> getAvailableUserCoupons(Long userId) {
                List<UserCoupon> availableUserCoupons = userCouponRepository.findAvailableCouponsByUserId(userId);

                // N+1 문제 해결: 필요한 쿠폰 ID들을 한 번에 조회
                Set<Long> couponIds = availableUserCoupons.stream()
                                .map(UserCoupon::getCouponId)
                                .collect(Collectors.toSet());

                Map<Long, Coupon> couponMap = couponRepository.findAllById(couponIds).stream()
                                .collect(Collectors.toMap(Coupon::getId, coupon -> coupon));

                return availableUserCoupons.stream()
                                .map(userCoupon -> {
                                        Coupon coupon = couponMap.get(userCoupon.getCouponId());
                                        return convertToUserCouponResponse(userCoupon, coupon);
                                })
                                .toList();
        }

        /**
         * 쿠폰 사용 가능 여부 검증 및 할인 금액 계산
         */
        public CouponValidationResponse validateAndCalculateDiscount(Long userId, Long couponId,
                        BigDecimal orderAmount) {
                try {
                        UserCoupon userCoupon = userCouponRepository.findByUserIdAndCouponId(userId, couponId)
                                        .orElseThrow(() -> new IllegalArgumentException("보유하지 않은 쿠폰입니다."));

                        Coupon coupon = couponRepository.findById(couponId)
                                        .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

                        if (!userCoupon.isUsable()) {
                                return new CouponValidationResponse(
                                                couponId, userId, false, BigDecimal.ZERO, orderAmount,
                                                "사용할 수 없는 쿠폰입니다. (상태: " + userCoupon.getStatus().getDescription()
                                                                + ")");
                        }

                        BigDecimal discountAmount = coupon.calculateDiscountAmount(orderAmount);
                        BigDecimal finalAmount = orderAmount.subtract(discountAmount);

                        return new CouponValidationResponse(
                                        couponId, userId, true, discountAmount, finalAmount, null);

                } catch (Exception e) {
                        log.warn("쿠폰 검증 실패: userId = {}, couponId = {}, reason = {}",
                                        userId, couponId, e.getMessage());

                        return new CouponValidationResponse(
                                        couponId, userId, false, BigDecimal.ZERO, orderAmount, e.getMessage());
                }
        }

        /**
         * 쿠폰 사용 처리 - 원자적 UPDATE ("사용 가능 상태일 때만 사용 완료로 바꿔라")
         *
         * 과거에는 상태를 읽고 → use() → 저장해서, 같은 사용자의 동시 주문이 모두 "사용 가능"을 보고
         * 쿠폰 한 장을 여러 주문에 할인으로 썼다. 주문의 사용자 분산락이 1차로 막고, 이 UPDATE가 안전망이 된다.
         */
        public BigDecimal useCoupon(Long userId, Long couponId, BigDecimal orderAmount) {
                UserCoupon userCoupon = userCouponRepository.findByUserIdAndCouponId(userId, couponId)
                                .orElseThrow(() -> new IllegalArgumentException("보유하지 않은 쿠폰입니다."));

                Coupon coupon = couponRepository.findById(couponId)
                                .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

                BigDecimal discountAmount = coupon.calculateDiscountAmount(orderAmount);

                if (!userCouponRepository.markUsed(userId, couponId)) {
                        if (userCoupon.getStatus() == UserCoupon.CouponStatus.EXPIRED) {
                                throw new kr.hhplus.be.server.coupon.exception.CouponExpiredException(
                                                ErrorCode.COUPON_EXPIRED);
                        }
                        throw new kr.hhplus.be.server.coupon.exception.CouponAlreadyUsedException(
                                        ErrorCode.COUPON_ALREADY_USED);
                }

                return discountAmount;
        }

        /**
         * 특정 쿠폰 조회
         */
        public AvailableCouponResponse getCoupon(Long couponId) {
                Coupon coupon = couponRepository.findById(couponId)
                                .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

                return convertToAvailableResponse(coupon);
        }

        /**
         * 쿠폰 생성 (관리자 기능) - 트랜잭션을 인프라 레이어로 이동
         */
        public AvailableCouponResponse createCoupon(String name, Coupon.DiscountType discountType,
                        BigDecimal discountValue, Integer totalQuantity,
                        BigDecimal maxDiscountAmount, BigDecimal minimumOrderAmount,
                        java.time.LocalDateTime expiredAt) {
                Coupon coupon = new Coupon(name, discountType, discountValue, totalQuantity,
                                maxDiscountAmount, minimumOrderAmount, expiredAt);
                Coupon savedCoupon = couponRepository.save(coupon);

                return convertToAvailableResponse(savedCoupon);
        }

        /**
         * 쿠폰 발급 통계 조회 (관리자용)
         */
        public Map<String, Object> getCouponStatistics(Long couponId) {
                Coupon coupon = couponRepository.findById(couponId)
                                .orElseThrow(() -> new CouponNotFoundException(ErrorCode.COUPON_NOT_FOUND));

                return Map.of(
                                "couponId", coupon.getId(),
                                "couponName", coupon.getName(),
                                "totalQuantity", coupon.getTotalQuantity(),
                                "issuedQuantity", coupon.getIssuedQuantity(),
                                "remainingQuantity", coupon.getRemainingQuantity(),
                                "issuanceRate", (double) coupon.getIssuedQuantity() / coupon.getTotalQuantity() * 100,
                                "isExhausted", coupon.isExhausted(),
                                "isExpired", coupon.isExpired());
        }

        private AvailableCouponResponse convertToAvailableResponse(Coupon coupon) {
                return new AvailableCouponResponse(
                                coupon.getId(),
                                coupon.getName(),
                                coupon.getDiscountType().name(),
                                coupon.getDiscountValue(),
                                coupon.getMaxDiscountAmount(),
                                coupon.getMinimumOrderAmount(),
                                coupon.getRemainingQuantity(),
                                coupon.getTotalQuantity(),
                                coupon.getExpiredAt());
        }

        private IssuedCouponResponse convertToIssuedResponse(UserCoupon userCoupon, Coupon coupon) {
                return new IssuedCouponResponse(
                                userCoupon.getId(),
                                coupon.getId(),
                                userCoupon.getUserId(),
                                coupon.getName(),
                                coupon.getDiscountType().name(),
                                coupon.getDiscountValue(),
                                coupon.getMaxDiscountAmount(),
                                coupon.getMinimumOrderAmount(),
                                coupon.getExpiredAt(),
                                userCoupon.getCreatedAt(),
                                userCoupon.getStatus().name());
        }

        /**
         * UserCoupon과 Coupon을 UserCouponResponse DTO로 변환
         */
        private UserCouponResponse convertToUserCouponResponse(UserCoupon userCoupon, Coupon coupon) {
                if (coupon == null) {
                        return new UserCouponResponse(
                                        userCoupon.getId(),
                                        userCoupon.getCouponId(),
                                        "삭제된 쿠폰",
                                        "UNKNOWN",
                                        BigDecimal.ZERO,
                                        BigDecimal.ZERO,
                                        BigDecimal.ZERO,
                                        userCoupon.getStatus().name(),
                                        null,
                                        userCoupon.getCreatedAt(),
                                        userCoupon.getUsedAt());
                }

                return new UserCouponResponse(
                                userCoupon.getId(),
                                coupon.getId(),
                                coupon.getName(),
                                coupon.getDiscountType().name(),
                                coupon.getDiscountValue(),
                                coupon.getMaxDiscountAmount(),
                                coupon.getMinimumOrderAmount(),
                                userCoupon.getStatus().name(),
                                coupon.getExpiredAt(),
                                userCoupon.getCreatedAt(),
                                userCoupon.getUsedAt());
        }
}