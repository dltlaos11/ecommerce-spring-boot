package kr.hhplus.be.server.common.lock;

import kr.hhplus.be.server.common.exception.BusinessException;
import kr.hhplus.be.server.common.exception.ErrorCode;

/**
 * 분산락 관련 예외
 */
public class DistributedLockException extends BusinessException {

    // 과거에는 INTERNAL_ERROR(500)였다. 락을 못 잡는 건 서버 버그가 아니라 경합이나 Redis 장애라 재시도할 수 있다.
    // (실측: Redis를 내린 상태에서 주문이 500으로 응답)
    public DistributedLockException(String message) {
        super(ErrorCode.LOCK_ACQUISITION_FAILED, message);
    }

    public DistributedLockException(String message, Throwable cause) {
        super(ErrorCode.LOCK_ACQUISITION_FAILED, message, cause);
    }
}