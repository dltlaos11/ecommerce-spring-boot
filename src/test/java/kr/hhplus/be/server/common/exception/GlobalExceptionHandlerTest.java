package kr.hhplus.be.server.common.exception;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class GlobalExceptionHandlerTest {

    private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

    @Test
    @DisplayName("Kafka 같은 의존 시스템 장애로 발행에 실패하면 500이 아니라 503으로 응답한다")
    void 발행_실패는_503으로_응답한다() {
        // 500은 "서버 버그", 503은 "의존 시스템이 일시적으로 안 됨 → 잠시 후 재시도 가능"
        var response = handler.handleBusinessException(
                new BusinessException(ErrorCode.EVENT_PUBLISH_FAILED, "Kafka 이벤트 발행 실패"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().getError().getCode()).isEqualTo("EVENT_PUBLISH_FAILED");
    }

    @Test
    @DisplayName("분산락을 못 잡으면 503 - 경합이나 Redis 장애는 재시도할 수 있다")
    void 분산락_획득_실패는_503() {
        var response = handler.handleBusinessException(
                new kr.hhplus.be.server.common.lock.DistributedLockException("분산락 획득 실패: [ecommerce:product:1]"));

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(response.getBody().getError().getCode()).isEqualTo("LOCK_ACQUISITION_FAILED");
    }

    @Test
    @DisplayName("Redis 명령 타임아웃·연결 실패는 500이 아니라 503 - 과거 Redis 장애 중 비동기 쿠폰 요청이 500이었다")
    void 저장소_일시_장애는_503() {
        var timeout = handler.handleDataStoreUnavailable(
                new org.springframework.dao.QueryTimeoutException("Redis command timed out"));
        var connection = handler.handleDataStoreUnavailable(
                new org.springframework.data.redis.RedisConnectionFailureException("Unable to connect to Redis"));

        assertThat(timeout.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(timeout.getBody().getError().getCode()).isEqualTo("SERVICE_UNAVAILABLE");
        assertThat(connection.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }
}
