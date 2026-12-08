package kr.hhplus.be.server.common.exception;

import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import kr.hhplus.be.server.common.response.CommonResponse;
import lombok.extern.slf4j.Slf4j;

/**
 * 전역 예외 처리기
 * 
 * 설계 원칙:
 * - 모든 예외를 CommonResponse 형태로 통일
 * - 비즈니스 예외와 시스템 예외 구분 처리
 * - 적절한 HTTP 상태 코드 반환
 * - 보안을 위해 내부 에러 정보 노출 최소화
 * 
 * 책임:
 * - BusinessException 처리
 * - Validation 예외 처리
 * - 시스템 예외 처리
 * - 에러 로깅
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    /**
     * 비즈니스 예외 처리
     * 
     * 잔액 부족, 상품 없음, 쿠폰 소진 등 비즈니스 로직에서 발생하는 예외
     */
    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<CommonResponse<Void>> handleBusinessException(BusinessException e) {
        log.warn("🚨 비즈니스 예외 발생: {} - {}", e.getErrorCode().getCode(), e.getMessage());

        CommonResponse<Void> response = CommonResponse.error(
                e.getErrorCode().getCode(),
                e.getErrorCode().getMessage());

        HttpStatus status = determineHttpStatus(e.getErrorCode());
        return ResponseEntity.status(status).body(response);
    }

    /**
     * 저장소(Redis·DB) 일시 장애 → 503
     *
     * Spring이 저장소별 예외를 공통 계층으로 변환해 주므로 두 가지로 Redis와 DB를 함께 처리한다.
     * - QueryTimeoutException: 명령·쿼리 타임아웃 (예: Lettuce "Redis command timed out")
     * - DataAccessResourceFailureException: 연결 실패 (RedisConnectionFailureException, DB 커넥션 획득 실패 등)
     * 과거에는 마지막의 Exception 처리기로 떨어져 500이 됐다(실측: Redis 중지 중 비동기 쿠폰 요청이 500).
     * 서버 버그가 아니라 의존 시스템 장애라 클라이언트가 잠시 후 재시도할 수 있다.
     */
    @ExceptionHandler({ QueryTimeoutException.class, DataAccessResourceFailureException.class })
    public ResponseEntity<CommonResponse<Void>> handleDataStoreUnavailable(DataAccessException e) {
        log.error("🔌 저장소 일시 장애: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                .body(CommonResponse.error(ErrorCode.SERVICE_UNAVAILABLE.getCode(),
                        ErrorCode.SERVICE_UNAVAILABLE.getMessage()));
    }

    /**
     * Validation 예외 처리
     * 
     * @Valid 어노테이션으로 검증 실패 시 발생
     */
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<CommonResponse<Void>> handleValidationException(MethodArgumentNotValidException e) {
        log.warn("🚨 요청 데이터 검증 실패: {}", e.getMessage());

        // 첫 번째 필드 에러 메시지 추출
        String errorMessage = "입력 값이 올바르지 않습니다.";
        if (e.getBindingResult().hasErrors()) {
            FieldError fieldError = e.getBindingResult().getFieldErrors().get(0);
            errorMessage = fieldError.getDefaultMessage();
        }

        CommonResponse<Void> response = CommonResponse.error(
                ErrorCode.VALIDATION_ERROR.getCode(),
                errorMessage);

        return ResponseEntity.badRequest().body(response);
    }

    /**
     * IllegalArgumentException 처리
     * 
     * 잘못된 파라미터 등으로 발생하는 예외
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<CommonResponse<Void>> handleIllegalArgumentException(IllegalArgumentException e) {
        log.warn("🚨 잘못된 파라미터: {}", e.getMessage());

        CommonResponse<Void> response = CommonResponse.error(
                ErrorCode.INVALID_PARAMETER.getCode(),
                e.getMessage());

        return ResponseEntity.badRequest().body(response);
    }

    /**
     * 요청 본문/파라미터 형식 오류 처리
     *
     * 깨진 JSON, 숫자 자리에 문자열 등 클라이언트 입력 문제 → 400
     */
    @ExceptionHandler({ HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class })
    public ResponseEntity<CommonResponse<Void>> handleMalformedRequest(Exception e) {
        log.warn("🚨 요청 형식 오류: {}", e.getMessage());

        CommonResponse<Void> response = CommonResponse.error(
                ErrorCode.INVALID_PARAMETER.getCode(),
                "요청 형식이 올바르지 않습니다.");

        return ResponseEntity.badRequest().body(response);
    }

    /**
     * 시스템 예외 처리
     *
     * 예상하지 못한 모든 예외 처리 (보안상 상세 정보 노출 금지)
     */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<CommonResponse<Void>> handleException(Exception e) {
        // Spring MVC의 4xx 예외(필수 파라미터 누락, 없는 경로, 미지원 메서드 등)는 ErrorResponse로 상태를 들고 온다.
        // 이를 500으로 바꾸면 클라이언트 실수가 서버 장애로 집계되므로 원래 상태를 유지한다.
        if (e instanceof ErrorResponse errorResponse && errorResponse.getStatusCode().is4xxClientError()) {
            log.warn("🚨 클라이언트 요청 오류: {}", e.getMessage());

            ErrorCode errorCode = errorResponse.getStatusCode().value() == 404
                    ? ErrorCode.NOT_FOUND
                    : ErrorCode.INVALID_PARAMETER;

            return ResponseEntity.status(errorResponse.getStatusCode())
                    .body(CommonResponse.error(errorCode.getCode(), errorCode.getMessage()));
        }

        log.error("🔥 예상치 못한 시스템 오류 발생", e);

        CommonResponse<Void> response = CommonResponse.error(
                ErrorCode.INTERNAL_ERROR.getCode(),
                ErrorCode.INTERNAL_ERROR.getMessage());

        return ResponseEntity.internalServerError().body(response);
    }

    /**
     * ErrorCode에 따른 HTTP 상태 코드 결정
     */
    private HttpStatus determineHttpStatus(ErrorCode errorCode) {
        return switch (errorCode) {
            // 400 Bad Request
            case INVALID_PARAMETER, VALIDATION_ERROR,
                    INVALID_CHARGE_AMOUNT, INSUFFICIENT_BALANCE,
                    INSUFFICIENT_STOCK, OUT_OF_STOCK,
                    MINIMUM_ORDER_AMOUNT_NOT_MET, ORDER_ITEMS_EMPTY ->
                HttpStatus.BAD_REQUEST;

            // 404 Not Found
            case USER_NOT_FOUND, PRODUCT_NOT_FOUND, ORDER_NOT_FOUND,
                    COUPON_NOT_FOUND, NOT_FOUND ->
                HttpStatus.NOT_FOUND;

            // 409 Conflict
            case BALANCE_CONCURRENCY_ERROR, COUPON_EXHAUSTED,
                    COUPON_ALREADY_ISSUED, COUPON_ALREADY_USED,
                    ORDER_ALREADY_PAID, CONFLICT ->
                HttpStatus.CONFLICT;

            // 429 Too Many Requests (한도 초과)
            case DAILY_CHARGE_LIMIT_EXCEEDED, MAX_BALANCE_LIMIT_EXCEEDED ->
                HttpStatus.TOO_MANY_REQUESTS;

            // 503 Service Unavailable (의존 시스템 일시 장애 - 재시도 가능)
            case EVENT_PUBLISH_FAILED, LOCK_ACQUISITION_FAILED, SERVICE_UNAVAILABLE ->
                HttpStatus.SERVICE_UNAVAILABLE;

            // 500 Internal Server Error
            case INTERNAL_ERROR, PAYMENT_FAILED, PAYMENT_TIMEOUT ->
                HttpStatus.INTERNAL_SERVER_ERROR;

            // 기본값: 400 Bad Request
            default -> HttpStatus.BAD_REQUEST;
        };
    }
}