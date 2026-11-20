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
}
