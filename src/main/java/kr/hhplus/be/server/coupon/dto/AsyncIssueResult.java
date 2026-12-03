package kr.hhplus.be.server.coupon.dto;

/**
 * 비동기 발급 확정 결과 (Kafka 컨슈머용)
 *
 * 중복과 소진은 예외가 아니라 결과로 돌려준다. 같은 메시지가 다시 오는 것도, Redis 판정과 DB가
 * 어긋나는 것도 재시도로 해결되지 않는 정상 상황이기 때문이다. 예외는 재시도할 가치가 있는 장애에만 쓴다.
 */
public record AsyncIssueResult(Outcome outcome, Long userCouponId) {

    public enum Outcome {
        ISSUED,          // 이번 처리로 발급
        ALREADY_ISSUED,  // 이미 발급된 상태 (재전달된 메시지)
        EXHAUSTED        // DB 기준 소진
    }

    public static AsyncIssueResult issued(Long userCouponId) {
        return new AsyncIssueResult(Outcome.ISSUED, userCouponId);
    }

    public static AsyncIssueResult alreadyIssued(Long userCouponId) {
        return new AsyncIssueResult(Outcome.ALREADY_ISSUED, userCouponId);
    }

    public static AsyncIssueResult exhausted() {
        return new AsyncIssueResult(Outcome.EXHAUSTED, null);
    }
}
