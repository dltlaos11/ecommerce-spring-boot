package kr.hhplus.be.server.integration;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;

import kr.hhplus.be.server.common.response.CommonResponse;
import kr.hhplus.be.server.common.test.IntegrationTestBase;

/**
 * 간단한 통합테스트 검증
 * 
 * 목적:
 * - 기본적인 API 엔드포인트 동작 확인
 * - TestContainers 환경에서의 Spring Boot 구동 검증
 * - 404 에러 원인 파악
 */
@DisplayName("간단한 통합테스트 검증")
@Transactional
class SimpleIntegrationTest extends IntegrationTestBase {

    @Test
    @DisplayName("Spring Boot Actuator Health Check - 가장 기본적인 엔드포인트")
    void health_check_테스트() {
        // When: Health Check API 호출
        ResponseEntity<String> response = restTemplate.getForEntity("/actuator/health", String.class);

        // Then: 200 OK 응답 확인
        System.out.println("🔍 Health Check 응답: " + response.getStatusCode());
        System.out.println("🔍 Response Body: " + response.getBody());

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    @DisplayName("상품 목록 API 기본 동작 확인")
    void 상품목록API_기본동작확인() {
        // When
        ResponseEntity<CommonResponse> response = restTemplate.getForEntity("/api/v1/products", CommonResponse.class);

        // Then: 과거에는 404면 디버그 출력만 하고 통과했다. 엔드포인트가 없어지면 실패해야 한다.
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isNotNull();
        assertThat(response.getBody().isSuccess()).isTrue();
    }
}