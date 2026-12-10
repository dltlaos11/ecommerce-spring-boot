package kr.hhplus.be.server.product.repository;

import java.util.List;
import java.util.Optional;

import kr.hhplus.be.server.product.domain.Product;

/**
 * 상품 저장소 인터페이스
 * 
 * ✨ 설계 원칙:
 * - DIP(의존성 역전 원칙) 적용: Service는 이 인터페이스에만 의존
 * - 구현 기술(JPA, MongoDB 등)로부터 비즈니스 로직 격리
 * - 테스트 시 Mock 객체로 쉽게 대체 가능
 * 
 * 🎯 책임:
 * - 상품 조회·저장, 재고의 원자적 차감(decreaseStock)
 *
 * 삭제 메서드는 두지 않는다. FK 없이 ID로 참조하므로, 상품을 물리 삭제하면 그 상품을 가리키던 주문 항목이
 * 고아가 되는데 DB가 막아 주지 않는다. 판매 중지가 필요해지면 상태 값으로 표시한다.
 * (주문 항목은 상품명·가격을 스냅샷으로 들고 있어 주문 내역 자체는 상품 없이도 보인다)
 */
public interface ProductRepository {

    /**
     * ID로 상품 조회
     * 
     * @param id 상품 ID
     * @return 상품 정보 (Optional로 null 안전성 보장)
     */
    Optional<Product> findById(Long id);

    /**
     * 모든 상품 목록 조회
     * 
     * @return 전체 상품 목록
     */
    List<Product> findAll();

    /**
     * 여러 ID로 상품 목록 조회 (랭킹 시스템용)
     * 
     * @param ids 상품 ID 목록
     * @return 해당하는 상품 목록
     */
    List<Product> findAllById(List<Long> ids);

    /**
     * 상품 저장 (생성 또는 수정)
     * 
     * @param product 저장할 상품
     * @return 저장된 상품 (ID가 할당된 상태)
     */
    Product save(Product product);

    /**
     * 재고를 원자적으로 차감한다. 재고가 충분할 때만 줄인다.
     *
     * @return 차감했으면 true, 재고 부족이거나 없는 상품이면 false
     */
    boolean decreaseStock(Long productId, int quantity);

    /**
     * 상품명으로 검색
     * 
     * @param name 검색할 상품명 (부분 일치)
     * @return 일치하는 상품 목록
     */
    List<Product> findByNameContaining(String name);

    /**
     * 가격 범위로 상품 검색
     * 
     * @param minPrice 최소 가격
     * @param maxPrice 최대 가격
     * @return 가격 범위에 해당하는 상품 목록
     */
    List<Product> findByPriceBetween(java.math.BigDecimal minPrice, java.math.BigDecimal maxPrice);

    /**
     * 재고가 있는 상품만 조회
     * 
     * @return 재고가 0보다 큰 상품 목록
     */
    List<Product> findByStockQuantityGreaterThan(Integer quantity);
}
