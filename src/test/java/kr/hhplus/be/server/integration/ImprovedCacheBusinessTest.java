package kr.hhplus.be.server.integration;

import kr.hhplus.be.server.common.test.IntegrationTestBase;
import kr.hhplus.be.server.product.dto.ProductResponse;
import kr.hhplus.be.server.support.BusinessTestHelper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

/**
 * 주문 후 상품 캐시가 지워져, 다음 조회가 바뀐 재고를 보여주는지 (HTTP 주문 → 커밋 후 캐시 삭제 → HTTP 조회)
 *
 * 주문 전에 상세 조회로 캐시를 채워 둔다. 채우지 않으면 주문 후 조회가 원래 캐시 미스라, 캐시 삭제가 고장 나도 통과한다.
 * 캐시 키·무효화의 단위 검증은 CacheIntegrationTest, Redis 장애 시 동작은 RedisOutageIntegrationTest가 맡는다.
 *
 * 과거에는 응답 시간만 재는 테스트(3회 조회 0.5초 이내 등)와, 장애를 일으키지 않고 평범한 주문만 하는 "캐시 장애" 테스트가 있었다.
 * 캐시가 없어도 통과하고 느린 환경에서는 이유 없이 실패할 수 있어 제거했다.
 */
@DisplayName("캐시 비즈니스 효과 통합 테스트")
class ImprovedCacheBusinessTest extends IntegrationTestBase {

    @Autowired
    private BusinessTestHelper businessHelper;

    @Test
    @DisplayName("주문 후 상품 정보가 즉시 업데이트되어 사용자에게 정확한 정보를 제공한다")
    void 주문_후_상품정보_즉시_업데이트() {
        // Given: 사용자가 상품 주문 준비
        Long userId = businessHelper.테스트_사용자_생성();
        BigDecimal 충전금액 = new BigDecimal("200000");
        ProductResponse 주문전상품 = businessHelper.가격_범위내_재고_충분한_상품_선택(2, 충전금액);
        int 주문수량 = 1;
        
        businessHelper.잔액_충전(userId, 충전금액);
        // 캐시를 채운다 (products::{id})
        assertThat(businessHelper.상품_조회(주문전상품.id()).stockQuantity()).isEqualTo(주문전상품.stockQuantity());

        // When: 사용자가 주문 완료
        businessHelper.주문_생성(userId, 주문전상품.id(), 주문수량);
        
        // Then: 다른 사용자가 바로 조회했을 때 정확한 재고 표시 (캐시 무효화 효과)
        ProductResponse 주문후상품 = businessHelper.상품_조회(주문전상품.id());
        int 예상재고 = 주문전상품.stockQuantity() - 주문수량;
        
        assertAll(
            () -> assertThat(주문후상품.stockQuantity()).isEqualTo(예상재고),
            () -> assertThat(주문후상품.id()).isEqualTo(주문전상품.id()),
            () -> assertThat(주문후상품.name()).isEqualTo(주문전상품.name())
        );
    }
}