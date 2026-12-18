package kr.hhplus.be.server.common.swagger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.method.HandlerMethod;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import kr.hhplus.be.server.coupon.controller.CouponController;

@DisplayName("Swagger 오류 응답 문서")
class ErrorResponseCustomizerTest {

    private final ErrorResponseCustomizer customizer = new ErrorResponseCustomizer();

    @Test
    @DisplayName("선언한 오류 코드와 자동 코드를 HTTP 상태별로 묶고, 코드마다 실제 응답 형식의 예시를 단다")
    void 상태별로_묶어_예시를_단다() {
        ApiResponses responses = customize(CouponController.class, "issueCoupon");

        assertThat(responses.keySet()).containsExactlyInAnyOrder("201", "400", "404", "409", "503");
        assertThat(exampleNames(responses.get("400")))
                .containsExactlyInAnyOrder("INVALID_PARAMETER", "VALIDATION_ERROR", "COUPON_ISSUE_TYPE_MISMATCH", "COUPON_EXPIRED");
        assertThat(exampleNames(responses.get("404"))).containsExactly("COUPON_NOT_FOUND");
        assertThat(exampleNames(responses.get("409")))
                .containsExactlyInAnyOrder("COUPON_EXHAUSTED", "COUPON_ALREADY_ISSUED");
        assertThat(exampleNames(responses.get("503"))).containsExactly("LOCK_ACQUISITION_FAILED");

        Example example = responses.get("409").getContent().get("application/json").getExamples().get("COUPON_ALREADY_ISSUED");
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) example.getValue();
        assertThat(body).containsEntry("success", false).containsKey("timestamp");
        assertThat(body.get("error")).isEqualTo(Map.of("code", "COUPON_ALREADY_ISSUED", "message", "이미 발급받은 쿠폰입니다."));
    }

    @Test
    @DisplayName("파라미터도 선언한 오류도 없는 API는 손대지 않는다")
    void 오류가_없으면_그대로() {
        ApiResponses responses = customize(CouponController.class, "getAvailableCoupons");

        assertThat(responses.keySet()).containsExactly("200");
    }

    private ApiResponses customize(Class<?> controller, String methodName) {
        Method method = Arrays.stream(controller.getMethods())
                .filter(m -> m.getName().equals(methodName))
                .findFirst().orElseThrow();
        Operation operation = new Operation().responses(new ApiResponses()
                .addApiResponse(methodName.startsWith("issue") ? "201" : "200", new ApiResponse().description("성공")));

        return customizer.customize(operation, new HandlerMethod(mock(controller), method)).getResponses();
    }

    private java.util.Set<String> exampleNames(ApiResponse response) {
        return response.getContent().get("application/json").getExamples().keySet();
    }
}
