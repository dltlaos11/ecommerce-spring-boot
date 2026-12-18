package kr.hhplus.be.server.common.lock;

/**
 * 분산락 키 정의 - 키는 "요청"이 아니라 "보호할 자원"에 대응한다
 *
 * 같은 자원을 건드리는 모든 경로는 반드시 여기 정의된 같은 키를 잡아야 한다.
 * 경로마다 키 문자열을 따로 만들었다가 실제로 데이터가 틀어졌다.
 * - 주문은 상품 목록 전체를 키 하나로 만들어, 상품이 겹치는 다른 주문을 막지 못했다 (재고 분실)
 * - 충전만 사용자 키를 잡고 주문은 잡지 않아, 같은 사용자의 잔액을 동시에 덮어썼다 (잔액 분실)
 */
public final class LockKeys {

    private static final String PREFIX = "ecommerce:";

    private LockKeys() {
    }

    /**
     * 사용자가 소유한 자원(잔액, 보유 쿠폰 상태). 충전과 주문이 함께 잡는다.
     */
    public static String user(Long userId) {
        return PREFIX + "user:" + userId;
    }

    /**
     * 상품 재고. 주문이 상품마다 잡는다.
     */
    public static String product(Long productId) {
        return PREFIX + "product:" + productId;
    }

    /**
     * 쿠폰 발급 수량. 동기 발급이 잡는다.
     */
    public static String couponIssue(Long couponId) {
        return PREFIX + "coupon:issue:" + couponId;
    }
}
