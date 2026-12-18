package kr.hhplus.be.server.order.repository;


import kr.hhplus.be.server.order.domain.Payment;

/**
 * 결제 저장소 인터페이스
 * 
 * 설계 원칙:
 * - DIP(의존성 역전 원칙) 적용
 * - 결제 이력 관리 지원
 * - 주문별 결제 정보 추적
 * 
 * 책임:
 * - 결제 CRUD 기본 연산
 * - 주문별 결제 정보 조회
 * - 사용자별 결제 이력 조회
 */
public interface PaymentRepository {

    /**
     * 결제 저장 (생성 또는 수정)
     * 
     * @param payment 저장할 결제
     * @return 저장된 결제 (ID가 할당된 상태)
     */
    Payment save(Payment payment);
}