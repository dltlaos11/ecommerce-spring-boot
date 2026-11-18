package kr.hhplus.be.server.balance.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import kr.hhplus.be.server.balance.domain.BalanceHistory;
import kr.hhplus.be.server.balance.domain.UserBalance;
import kr.hhplus.be.server.balance.dto.BalanceHistoryResponse;
import kr.hhplus.be.server.balance.dto.BalanceResponse;
import kr.hhplus.be.server.balance.dto.ChargeBalanceResponse;
import kr.hhplus.be.server.balance.exception.InsufficientBalanceException;
import kr.hhplus.be.server.balance.exception.InvalidChargeAmountException;
import kr.hhplus.be.server.balance.repository.BalanceHistoryRepository;
import kr.hhplus.be.server.balance.repository.UserBalanceRepository;
import kr.hhplus.be.server.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

// 분산락 기반 잔액 관리
@Slf4j
@Service
@RequiredArgsConstructor
public class BalanceService {

        private final UserBalanceRepository userBalanceRepository;
        private final BalanceHistoryRepository balanceHistoryRepository;

        /**
         * 잔액 조회
         *
         * 조회는 데이터를 생성하지 않는다(부수효과 없음).
         * 잔액 이력이 없는 사용자는 0원으로 간주해 응답만 만들며, 행은 첫 충전 시 생성된다.
         * (과거에는 여기서 행을 INSERT해 조회 API가 쓰기를 유발했고,
         *  readOnly 트랜잭션에서 "Connection is read-only" 오류가 발생했다)
         */
        public BalanceResponse getUserBalance(Long userId) {
                UserBalance userBalance = userBalanceRepository.findByUserId(userId)
                                .orElseGet(() -> new UserBalance(userId));

                return convertToBalanceResponse(userBalance);
        }

        /**
         * 잔액 충전
         * 트랜잭션 경계: 잔액 저장 + 이력 저장이 하나의 원자적 단위
         */
        /**
         * 잔액 충전 - 원자적 UPDATE ("한도를 넘지 않을 때만 더해라")
         *
         * 잔액은 주문 결제도 바꾸므로 "조회 → 계산 → 저장"하면 다른 트랜잭션의 차감을 덮어쓴다.
         * 사용자 분산락(LockKeys.user)이 충전과 주문을 줄 세우고, 이 원자적 UPDATE가 안전망이 된다.
         * 트랜잭션 경계: 잔액 변경 + 이력 저장이 하나의 원자적 단위
         */
        @Transactional
        public ChargeBalanceResponse chargeBalance(Long userId, BigDecimal amount) {
                log.debug("💰 잔액 충전 시작: userId = {}, amount = {}", userId, amount);

                UserBalance.validateChargeAmount(amount);

                // 첫 충전이면 잔액 행을 먼저 만든다 (같은 사용자의 동시 생성은 분산락 + user_id 유니크 제약이 막음)
                if (userBalanceRepository.findByUserId(userId).isEmpty()) {
                        createNewUserBalance(userId);
                }

                UserBalance chargedBalance = userBalanceRepository
                                .increaseBalance(userId, amount, UserBalance.MAX_BALANCE_LIMIT)
                                .orElseThrow(() -> new InvalidChargeAmountException(ErrorCode.MAX_BALANCE_LIMIT_EXCEEDED));

                BigDecimal currentBalance = chargedBalance.getBalance();
                BigDecimal previousBalance = currentBalance.subtract(amount);
                String transactionId = generateTransactionId("CHARGE");

                balanceHistoryRepository.save(BalanceHistory.createChargeHistory(
                                userId, amount, currentBalance, transactionId));

                log.debug("✅ 잔액 충전 완료: userId = {}, 이전잔액 = {}, 충전금액 = {}, 최종잔액 = {}",
                                userId, previousBalance, amount, currentBalance);

                return new ChargeBalanceResponse(userId, previousBalance, amount, currentBalance, transactionId);
        }

        /**
         * 잔액 차감 (주문 결제) - 원자적 UPDATE ("잔액이 충분할 때만 빼라")
         * 트랜잭션 경계: 잔액 차감 + 이력 저장이 하나의 원자적 단위
         */
        @Transactional
        public void deductBalance(Long userId, BigDecimal amount, String orderId) {
                log.debug("💳 잔액 차감 처리 시작: userId = {}, amount = {}, orderId = {}", userId, amount, orderId);

                if (amount == null || amount.compareTo(BigDecimal.ZERO) <= 0) {
                        throw new IllegalArgumentException("차감 금액은 0보다 커야 합니다.");
                }

                UserBalance deductedBalance = userBalanceRepository.decreaseBalance(userId, amount)
                                .orElseThrow(() -> {
                                        // 실패 사유 구분: 잔액 정보가 없는지, 잔액이 부족한지
                                        if (userBalanceRepository.findByUserId(userId).isEmpty()) {
                                                log.error("잔액 차감 실패 - 사용자 잔액 없음: userId = {}", userId);
                                                return new IllegalArgumentException("사용자 잔액을 찾을 수 없습니다.");
                                        }
                                        return new InsufficientBalanceException(ErrorCode.INSUFFICIENT_BALANCE);
                                });

                balanceHistoryRepository.save(BalanceHistory.createPaymentHistory(
                                userId, amount, deductedBalance.getBalance(), orderId));

                log.debug("💳 잔액 차감 완료: userId = {}, 차감 후 잔액 = {}", userId, deductedBalance.getBalance());
        }

        @Transactional
        public void refundBalance(Long userId, BigDecimal amount, String orderId) {
                UserBalance userBalance = userBalanceRepository.findByUserId(userId)
                                .orElseThrow(() -> {
                                        log.error("잔액 환불 실패 - 사용자 잔액 없음: userId = {}", userId);
                                        return new IllegalArgumentException("사용자 잔액을 찾을 수 없습니다.");
                                });

                userBalance.refund(amount);
                UserBalance savedBalance = userBalanceRepository.save(userBalance);

                BalanceHistory history = BalanceHistory.createRefundHistory(
                                userId, amount, savedBalance.getBalance(), orderId);
                balanceHistoryRepository.save(history);
        }

        public boolean hasEnoughBalance(Long userId, BigDecimal amount) {
                UserBalance userBalance = userBalanceRepository.findByUserId(userId)
                                .orElse(new UserBalance(userId));

                return userBalance.hasEnoughBalance(amount);
        }

        public List<BalanceHistoryResponse> getBalanceHistories(Long userId, int limit) {
                List<BalanceHistory> histories = balanceHistoryRepository
                                .findRecentHistoriesByUserId(userId, limit);

                return histories.stream()
                                .map(this::convertToHistoryResponse)
                                .toList();
        }

        public List<BalanceHistoryResponse> getBalanceHistoriesByType(Long userId,
                        BalanceHistory.TransactionType transactionType) {
                List<BalanceHistory> histories = balanceHistoryRepository
                                .findByUserIdAndTransactionType(userId, transactionType);

                return histories.stream()
                                .map(this::convertToHistoryResponse)
                                .toList();
        }

        /**
         * 동시성 안전한 잔액 충전 (분산락 기반)
         */
        @Transactional
        public ChargeBalanceResponse chargeBalanceWithConcurrencyControl(Long userId, BigDecimal amount) {
                log.info("🔒 동시성 제어 잔액 충전: userId = {}, amount = {}", userId, amount);

                // 분산락 환경에서는 일반 조회 사용 (동시성은 분산락이 보장)
                UserBalance userBalance = userBalanceRepository.findByUserId(userId)
                                .orElseGet(() -> createNewUserBalance(userId));

                BigDecimal previousBalance = userBalance.getBalance();
                userBalance.charge(amount);

                String transactionId = generateTransactionId("CHARGE");
                UserBalance savedBalance = userBalanceRepository.save(userBalance);

                BalanceHistory history = BalanceHistory.createChargeHistory(
                                userId, amount, savedBalance.getBalance(), transactionId);
                balanceHistoryRepository.save(history);

                log.info("✅ 동시성 제어 잔액 충전 완료: userId = {}, 최종잔액 = {}",
                                userId, savedBalance.getBalance());

                return new ChargeBalanceResponse(
                                userId, previousBalance, amount, savedBalance.getBalance(),
                                transactionId);
        }

        /**
         * 새 사용자 잔액 생성 (내부용)
         */
        private UserBalance createNewUserBalance(Long userId) {
                UserBalance newBalance = new UserBalance(userId);
                return userBalanceRepository.save(newBalance);
        }

        /**
         * 거래 ID 생성
         */
        private String generateTransactionId(String prefix) {
                return String.format("%s_%d_%s",
                                prefix,
                                System.currentTimeMillis(),
                                UUID.randomUUID().toString().substring(0, 8).toUpperCase());
        }

        /**
         * UserBalance를 BalanceResponse DTO로 변환
         */
        private BalanceResponse convertToBalanceResponse(UserBalance userBalance) {
                return new BalanceResponse(
                                userBalance.getUserId(),
                                userBalance.getBalance(),
                                userBalance.getUpdatedAt());
        }

        /**
         * BalanceHistory를 BalanceHistoryResponse DTO로 변환
         */
        private BalanceHistoryResponse convertToHistoryResponse(BalanceHistory history) {
                return new BalanceHistoryResponse(
                                history.getTransactionType().name(),
                                history.getAmount(),
                                history.getBalanceAfter(),
                                history.getCreatedAt());
        }
}