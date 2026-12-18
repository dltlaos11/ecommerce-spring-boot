package kr.hhplus.be.server.common.lock;

import java.util.List;

/**
 * 락 키 생성을 위한 인터페이스
 * Spring EL보다 안전하고 명확함
 *
 * 락 키는 "요청"이 아니라 "보호할 자원"에 대응해야 한다.
 * 같은 자원을 건드리는 모든 요청은 반드시 같은 키를 잡아야 서로를 막을 수 있다.
 */
public interface Lockable {

    /**
     * 락 키를 생성한다.
     * 형식: 서버명:기능:식별자
     * 예: "ecommerce:user:123" (키 이름은 LockKeys에 모아 정의)
     */
    String getLockKey();

    /**
     * 메서드 파라미터를 기반으로 락 키를 생성한다.
     * AOP에서 메서드 파라미터를 전달받아 정확한 키를 생성할 수 있도록 함
     *
     * @param methodArgs 메서드 파라미터 배열
     * @return 생성된 락 키
     */
    default String getLockKey(Object[] methodArgs) {
        return getLockKey();
    }

    /**
     * 한 요청이 여러 자원을 보호해야 할 때 자원마다 하나씩 락 키를 반환한다.
     * 예: 상품 여러 개를 주문하면 상품별 키를 모두 잡아야 한다.
     *
     * Aspect가 키를 정렬해 항상 같은 순서로 획득하므로(데드락 방지) 구현체는 순서를 신경 쓰지 않아도 된다.
     */
    default List<String> getLockKeys() {
        return List.of(getLockKey());
    }
}
