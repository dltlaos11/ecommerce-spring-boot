package kr.hhplus.be.server.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.library.Architectures.layeredArchitecture;
import static com.tngtech.archunit.library.dependencies.SlicesRuleDefinition.slices;

import java.util.Optional;
import java.util.stream.Stream;

import org.springframework.transaction.annotation.Transactional;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.domain.properties.HasAnnotations;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.common.lock.DistributedLock;

/**
 * 아키텍처 규칙
 *
 * 클래스 하나를 리플렉션으로 검사하는 테스트는 그 클래스만 지킨다. 새 클래스가 생기면 테스트를 또 써야 하고,
 * 구조가 바뀌면 이름과 내용이 어긋난 채 남는다(과거 "트랜잭션은 Service에 있다"는 이름으로 Service에 없음을 검사했다).
 * 지키기로 한 규칙은 여기서 해당하는 클래스 전체에 건다.
 */
@AnalyzeClasses(packages = "kr.hhplus.be.server", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String JAKARTA_TRANSACTIONAL = "jakarta.transaction.Transactional";

    // ==================== 의존 방향 ====================

    /**
     * 과거에 product ↔ order 순환이 있었다. 주문은 상품을 조회·차감하고(order → product),
     * 상품 서비스는 인기 상품을 집계하려고 주문 항목을 읽었다(product → order). 집계를 랭킹으로 옮겨 끊었다.
     */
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

    /**
     * controller → application(UseCase) → service → repository(인터페이스) ← infrastructure(JPA 구현)
     *
     * 서비스는 저장소 인터페이스에만 의존하고 JPA 구현(infrastructure)은 모른다(DIP). 아래 계층이 위 계층을 부르지 않는다.
     * 계층에 속하지 않는 패키지(consumer·cache·event·config 등)는 이 규칙의 대상이 아니다.
     */
    @ArchTest
    static final ArchRule 계층은_위에서_아래로만_의존한다 = layeredArchitecture()
            .consideringOnlyDependenciesInLayers()
            .layer("Controller").definedBy("..controller..")
            .layer("Application").definedBy("..application..")
            .layer("Service").definedBy("..service..")
            .layer("Repository").definedBy("..repository..")
            .layer("Infrastructure").definedBy("..infrastructure..")
            .whereLayer("Controller").mayNotBeAccessedByAnyLayer()
            .whereLayer("Application").mayOnlyBeAccessedByLayers("Controller")
            .whereLayer("Service").mayOnlyBeAccessedByLayers("Application")
            .whereLayer("Repository").mayOnlyBeAccessedByLayers("Service", "Infrastructure")
            .whereLayer("Infrastructure").mayNotBeAccessedByAnyLayer();

    // ==================== 트랜잭션 경계 ====================

    /**
     * 트랜잭션은 진입점(UseCase·컨슈머)이 TransactionTemplate으로 DB 쓰기 구간만 감싼다 (멘토 원칙).
     * 서비스·저장소가 @Transactional을 선언하면, 호출 측이 트랜잭션을 빠뜨려도 메서드별로 따로 커밋되며 조용히 동작한다.
     * 예외: OutboxEventRecorder(common.outbox)는 MANDATORY로 "호출 측 트랜잭션 안에서만" 기록하도록 강제한다.
     */
    @ArchTest
    static final ArchRule 서비스와_저장소는_트랜잭션을_선언하지_않는다 = classes()
            .that().resideInAnyPackage("..service..", "..repository..", "..infrastructure..")
            .should(트랜잭션을_선언하지_않는다());

    /**
     * UseCase의 쓰기 트랜잭션은 TransactionTemplate으로 쓰기 구간만 감싼다. 메서드 전체에 @Transactional을 걸면
     * 캐시 읽기·검증 동안에도 커넥션을 쥔다(과거 CreateOrderUseCase). @Transactional은 DB만 읽는 조회 UseCase의 readOnly만 허용한다.
     */
    @ArchTest
    static final ArchRule UseCase의_Transactional은_readOnly만_허용한다 = classes()
            .that().areAnnotatedWith(UseCase.class)
            .should(쓰기_트랜잭션을_선언하지_않는다());

    /**
     * 상품 조회는 대부분 캐시에서 끝난다. 트랜잭션(= 시작 시 커넥션 획득)을 열면 캐시를 읽는 동안에도 커넥션을 쥔다.
     */
    @ArchTest
    static final ArchRule 캐시를_거치는_상품_조회는_트랜잭션을_열지_않는다 = classes()
            .that().haveSimpleName("GetProductsUseCase")
            .should(트랜잭션을_선언하지_않는다());

    /**
     * 락은 트랜잭션보다 먼저 잡고 커밋 뒤에 푼다. 같은 메서드(또는 클래스)에 @Transactional이 있으면
     * 순서가 Aspect 우선순위에 달리고, 호출 측에서 트랜잭션을 열면 락이 커밋보다 먼저 풀린다.
     * 실행 중에는 DistributedLockAspect의 안전장치가 막고, 여기서는 빌드 때 잡는다.
     */
    @ArchTest
    static final ArchRule 분산락_메서드에는_Transactional을_함께_두지_않는다 = methods()
            .that().areAnnotatedWith(DistributedLock.class)
            .should(트랜잭션_없이_락만_건다());

    // ==================== UseCase 표기 ====================

    @ArchTest
    static final ArchRule UseCase는_application_패키지에_UseCase로_끝나는_이름으로_둔다 = classes()
            .that().areAnnotatedWith(UseCase.class)
            .should().resideInAPackage("..application..")
            .andShould().haveSimpleNameEndingWith("UseCase");

    @ArchTest
    static final ArchRule application의_UseCase로_끝나는_클래스는_UseCase를_단다 = classes()
            .that().resideInAPackage("..application..").and().haveSimpleNameEndingWith("UseCase")
            .should().beAnnotatedWith(UseCase.class);

    // ==================== 조건 ====================

    private static ArchCondition<JavaClass> 트랜잭션을_선언하지_않는다() {
        return new ArchCondition<>("클래스와 메서드에 @Transactional을 선언하지 않는다") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                annotatedElements(javaClass)
                        .filter(ArchitectureTest::hasTransactional)
                        .forEach(element -> events.add(SimpleConditionEvent.violated(element,
                                element + "에 @Transactional이 있다")));
            }
        };
    }

    private static ArchCondition<JavaClass> 쓰기_트랜잭션을_선언하지_않는다() {
        return new ArchCondition<>("@Transactional은 readOnly = true로만 선언한다") {
            @Override
            public void check(JavaClass javaClass, ConditionEvents events) {
                annotatedElements(javaClass)
                        .filter(element -> hasTransactional(element) && !isReadOnly(element))
                        .forEach(element -> events.add(SimpleConditionEvent.violated(element,
                                element + "에 쓰기 @Transactional이 있다 (TransactionTemplate으로 쓰기 구간만 감쌀 것)")));
            }
        };
    }

    private static ArchCondition<JavaMethod> 트랜잭션_없이_락만_건다() {
        return new ArchCondition<>("메서드와 그 클래스에 @Transactional이 없다") {
            @Override
            public void check(JavaMethod method, ConditionEvents events) {
                if (hasTransactional(method) || hasTransactional(method.getOwner())) {
                    events.add(SimpleConditionEvent.violated(method,
                            method.getFullName() + ": 분산락과 @Transactional이 함께 있다"));
                }
            }
        };
    }

    private static Stream<HasAnnotations<?>> annotatedElements(JavaClass javaClass) {
        return Stream.concat(Stream.<HasAnnotations<?>>of(javaClass), javaClass.getMethods().stream());
    }

    private static boolean hasTransactional(HasAnnotations<?> element) {
        return element.isAnnotatedWith(Transactional.class) || element.isAnnotatedWith(JAKARTA_TRANSACTIONAL);
    }

    private static boolean isReadOnly(HasAnnotations<?> element) {
        Optional<Transactional> transactional = element.tryGetAnnotationOfType(Transactional.class);
        return transactional.map(Transactional::readOnly).orElse(false);
    }
}
