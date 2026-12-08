package kr.hhplus.be.server.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/**
 * 아키텍처 규칙
 *
 * 과거에 product ↔ order 순환이 있었다. 주문은 상품을 조회·차감하고(order → product),
 * 상품 서비스는 인기 상품을 집계하려고 주문 항목을 읽었다(product → order). 집계를 랭킹으로 옮겨 끊었고,
 * 이 테스트가 다시 생기는 것을 막는다.
 */
@AnalyzeClasses(packages = "kr.hhplus.be.server", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    @ArchTest
    static final ArchRule 최상위_패키지_사이에_순환_의존이_없다 = slices()
            .matching("kr.hhplus.be.server.(*)..")
            .should().beFreeOfCycles();

    /**
     * API 진입점은 UseCase다. 컨트롤러가 서비스·저장소를 직접 부르면 진입점 규칙(락·트랜잭션 경계를 UseCase가 정함)이 깨진다.
     * 과거 비동기 쿠폰·랭킹·인기 상품 컨트롤러가 서비스를 직접 불렀다.
     * 예외: monitoring 패키지(운영·검증용으로 RedisTemplate을 직접 사용)는 controller 패키지가 아니라 대상이 아니다.
     */
    @ArchTest
    static final ArchRule 컨트롤러는_서비스나_저장소를_직접_부르지_않는다 = noClasses()
            .that().resideInAPackage("..controller..")
            .should().dependOnClassesThat().resideInAnyPackage("..service..", "..repository..", "..infrastructure..");
}
