package kr.hhplus.be.server.verification;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import kr.hhplus.be.server.balance.application.ChargeBalanceCommand;
import kr.hhplus.be.server.balance.application.ChargeBalanceUseCase;
import kr.hhplus.be.server.balance.repository.UserBalanceRepository;
import kr.hhplus.be.server.config.TestcontainersConfiguration;
import kr.hhplus.be.server.product.domain.Product;
import kr.hhplus.be.server.product.repository.ProductRepository;

/**
 * 설정이 빠지면 조용히 틀어지는 것들 (실제 MySQL)
 *
 * 과거에는 9개 테스트가 있었지만 대부분 항상 통과했다: 주입받은 빈의 isNotNull(주입이 실패하면 컨텍스트가 먼저 실패한다),
 * UseCase 결과의 isNotNull, 같은 트랜잭션 안에서 저장 직후 findById(1차 캐시라 DB에 가지 않는다).
 * 도메인 규칙은 ProductTest·UserBalanceTest·CouponTest로 옮겼다.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
@DisplayName("애플리케이션 설정 검증")
class ApplicationVerificationTest {

    @Autowired
    private ChargeBalanceUseCase chargeBalanceUseCase;

    @Autowired
    private UserBalanceRepository userBalanceRepository;

    @Autowired
    private ProductRepository productRepository;

    @Test
    @DisplayName("JPA Auditing이 켜져 있어 생성·수정 시각이 채워진다 (@EnableJpaAuditing이 빠지면 실패)")
    void JPA_Auditing_동작검증() {
        Product saved = productRepository.save(
                new Product("Auditing테스트_" + System.currentTimeMillis(), new BigDecimal("30000"), 5));

        Product found = productRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getCreatedAt()).isNotNull();
        assertThat(found.getUpdatedAt()).isNotNull();
        productRepository.delete(found);
    }

    @Test
    @DisplayName("충전 UseCase는 자기 트랜잭션을 열고 커밋한다 (호출 쪽 트랜잭션 없이도 DB에 남는다)")
    void 충전은_커밋된다() {
        Long userId = System.currentTimeMillis() % 100000 + 777L;

        var response = chargeBalanceUseCase.execute(new ChargeBalanceCommand(userId, new BigDecimal("25000")));

        assertThat(response.userId()).isEqualTo(userId);
        assertThat(response.currentBalance()).isEqualByComparingTo("25000");
        assertThat(userBalanceRepository.findByUserId(userId).orElseThrow().getBalance())
                .isEqualByComparingTo("25000");
    }
}
