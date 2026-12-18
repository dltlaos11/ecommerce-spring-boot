package kr.hhplus.be.server.common.swagger;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import kr.hhplus.be.server.common.exception.ErrorCode;

/**
 * 이 API가 응답할 수 있는 오류 코드 (Swagger 문서용)
 *
 * ErrorResponseCustomizer가 읽어 HTTP 상태별 응답과 예시를 만든다. HTTP 상태는 ErrorCode가 정하므로
 * 여기에는 코드만 적는다. 실제로 던지는 예외에서 확인한 코드만 적는다 (문서에 없는 오류가 나거나, 나지 않는 오류가 적히지 않도록).
 *
 * 경로 변수·요청 본문이 있으면 INVALID_PARAMETER, @Valid 요청이면 VALIDATION_ERROR는 자동으로 붙으니 적지 않는다.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ApiErrorCodes {

    ErrorCode[] value();
}
