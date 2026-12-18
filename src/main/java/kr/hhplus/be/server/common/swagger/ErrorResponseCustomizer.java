package kr.hhplus.be.server.common.swagger;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

import org.springdoc.core.customizers.OperationCustomizer;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.method.HandlerMethod;

import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.responses.ApiResponses;
import jakarta.validation.Valid;
import kr.hhplus.be.server.common.exception.ErrorCode;

/**
 * API마다 오류 응답(4xx·5xx)을 Swagger 문서에 넣는다
 *
 * 과거 문서에는 30개 API 모두 성공 응답만 있었다. 이 프로젝트의 핵심인 503(락 획득 실패, Redis·Kafka 장애)이
 * 문서에서는 보이지 않았다.
 *
 * - @ApiErrorCodes에 적은 코드 + 자동 코드(경로 변수·본문 → INVALID_PARAMETER, @Valid → VALIDATION_ERROR)
 * - HTTP 상태는 ErrorCode.getHttpStatus() (예외 처리기와 같은 값)로 묶고, 코드마다 실제 응답 형식의 예시를 단다
 */
@Component
public class ErrorResponseCustomizer implements OperationCustomizer {

    private static final String EXAMPLE_TIMESTAMP = "2026-12-11T14:00:00";

    @Override
    public Operation customize(Operation operation, HandlerMethod handlerMethod) {
        Set<ErrorCode> codes = errorCodesOf(handlerMethod);
        if (codes.isEmpty()) {
            return operation;
        }

        if (operation.getResponses() == null) {
            operation.setResponses(new ApiResponses());
        }

        Map<HttpStatus, Set<ErrorCode>> byStatus = codes.stream().collect(Collectors.groupingBy(
                ErrorCode::getHttpStatus, TreeMap::new, Collectors.toCollection(LinkedHashSet::new)));

        byStatus.forEach((status, statusCodes) ->
                operation.getResponses().addApiResponse(String.valueOf(status.value()), errorResponse(status, statusCodes)));
        return operation;
    }

    Set<ErrorCode> errorCodesOf(HandlerMethod handlerMethod) {
        Set<ErrorCode> codes = new LinkedHashSet<>();
        for (MethodParameter parameter : handlerMethod.getMethodParameters()) {
            if (parameter.hasParameterAnnotation(PathVariable.class)
                    || parameter.hasParameterAnnotation(RequestParam.class)
                    || parameter.hasParameterAnnotation(RequestBody.class)) {
                codes.add(ErrorCode.INVALID_PARAMETER); // 깨진 JSON, 타입이 안 맞는 경로 변수·파라미터
            }
            if (parameter.hasParameterAnnotation(Valid.class)) {
                codes.add(ErrorCode.VALIDATION_ERROR);
            }
        }
        ApiErrorCodes declared = handlerMethod.getMethodAnnotation(ApiErrorCodes.class);
        if (declared != null) {
            codes.addAll(List.of(declared.value()));
        }
        return codes;
    }

    private ApiResponse errorResponse(HttpStatus status, Set<ErrorCode> codes) {
        MediaType mediaType = new MediaType();
        Map<String, Example> examples = new LinkedHashMap<>();
        for (ErrorCode code : codes) {
            examples.put(code.getCode(), new Example().summary(code.getMessage()).value(body(code)));
        }
        mediaType.setExamples(examples);

        String description = status.getReasonPhrase() + ": "
                + codes.stream().map(ErrorCode::getCode).collect(Collectors.joining(", "));
        return new ApiResponse().description(description).content(new Content().addMediaType("application/json", mediaType));
    }

    private Map<String, Object> body(ErrorCode code) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("code", code.getCode());
        error.put("message", code.getMessage());

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("success", false);
        body.put("data", null);
        body.put("error", error);
        body.put("timestamp", EXAMPLE_TIMESTAMP);
        return body;
    }
}
