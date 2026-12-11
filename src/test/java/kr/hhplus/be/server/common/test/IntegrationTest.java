package kr.hhplus.be.server.common.test;

import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import kr.hhplus.be.server.config.TestcontainersConfiguration;

/**
 * 통합 테스트의 컨텍스트 설정을 하나로 묶는다
 *
 * Spring은 테스트 클래스의 컨텍스트 설정(웹 환경, import, 프로필, mock 빈 등)이 완전히 같을 때만 컨텍스트를 재사용한다.
 * 과거에는 기본 웹 환경(MOCK) 11개, RANDOM_PORT 13개, 자체 컨테이너를 띄우는 테스트 2개가 섞여 있었다.
 * 모든 통합 테스트가 이 어노테이션만 쓰면 컨텍스트와 컨테이너(MySQL·Redis)가 JVM에 한 번만 뜬다.
 *
 * 이 어노테이션 외에 @MockitoBean·@TestPropertySource·@DynamicPropertySource를 붙이면 컨텍스트가 하나 더 생기니 피한다.
 * 클래스끼리 DB·Redis를 공유하므로 테스트는 자기가 만든 데이터만 검증한다 (개수 대신 "내 데이터가 있는지").
 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestcontainersConfiguration.class)
@ActiveProfiles("test")
public @interface IntegrationTest {
}
