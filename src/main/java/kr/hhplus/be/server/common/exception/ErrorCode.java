package kr.hhplus.be.server.common.exception;

import static org.springframework.http.HttpStatus.BAD_REQUEST;
import static org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR;

import org.springframework.http.HttpStatus;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * 오류 코드와 HTTP 상태
 *
 * HTTP 상태를 여기 한 곳에 둔다. 예외 처리기(GlobalExceptionHandler)와 Swagger 오류 응답 문서(ApiErrorCodes)가
 * 같은 값을 읽으므로 문서와 실제 응답이 어긋나지 않는다. 과거에는 예외 처리기 안의 switch에 따로 있었다.
 */
@Getter
@RequiredArgsConstructor
public enum ErrorCode {
    // 공통 에러
    INVALID_PARAMETER("INVALID_PARAMETER", "잘못된 요청 파라미터입니다.", BAD_REQUEST),
    VALIDATION_ERROR("VALIDATION_ERROR", "입력 값이 올바르지 않습니다.", BAD_REQUEST),
    NOT_FOUND("NOT_FOUND", "요청한 리소스를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    INTERNAL_ERROR("INTERNAL_ERROR", "서버 내부 오류가 발생했습니다.", INTERNAL_SERVER_ERROR),
    CONFLICT("CONFLICT", "요청 처리 중 충돌이 발생했습니다.", HttpStatus.CONFLICT),
    // 의존 시스템(Kafka 등) 장애로 지금은 처리할 수 없음 → 503. 클라이언트는 잠시 후 재시도해도 된다
    EVENT_PUBLISH_FAILED("EVENT_PUBLISH_FAILED", "일시적으로 요청을 처리할 수 없습니다. 잠시 후 다시 시도해주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    // 분산락을 제한 시간 안에 못 잡음 (같은 자원에 요청이 몰렸거나 Redis 장애) → 503, 재시도 가능
    LOCK_ACQUISITION_FAILED("LOCK_ACQUISITION_FAILED", "요청이 몰려 지금은 처리할 수 없습니다. 잠시 후 다시 시도해주세요.", HttpStatus.SERVICE_UNAVAILABLE),
    // 저장소(Redis·DB)에 연결하지 못하거나 응답이 없음 → 503, 재시도 가능
    SERVICE_UNAVAILABLE("SERVICE_UNAVAILABLE", "일시적으로 서비스를 이용할 수 없습니다. 잠시 후 다시 시도해주세요.", HttpStatus.SERVICE_UNAVAILABLE),

    // 사용자 관련
    USER_NOT_FOUND("USER_NOT_FOUND", "사용자를 찾을 수 없습니다.", HttpStatus.NOT_FOUND),

    // 잔액 관련
    INSUFFICIENT_BALANCE("INSUFFICIENT_BALANCE", "잔액이 부족합니다.", BAD_REQUEST),
    // 한도 초과는 잔액 부족과 같은 성격(현재 잔액 기준으로 요청을 받을 수 없음)이라 400이다.
    // 과거에는 429였는데, 429는 요청 횟수 제한(rate limit)에 쓰는 상태라 클라이언트가 "잠시 후 재시도"로 오해할 수 있다.
    DAILY_CHARGE_LIMIT_EXCEEDED("DAILY_CHARGE_LIMIT_EXCEEDED", "일일 충전 한도를 초과했습니다.", BAD_REQUEST),
    MAX_BALANCE_LIMIT_EXCEEDED("MAX_BALANCE_LIMIT_EXCEEDED", "최대 보유 가능 잔액을 초과했습니다.", BAD_REQUEST),
    INVALID_CHARGE_AMOUNT("INVALID_CHARGE_AMOUNT", "충전 금액이 올바르지 않습니다.", BAD_REQUEST),
    BALANCE_CONCURRENCY_ERROR("BALANCE_CONCURRENCY_ERROR", "동시 처리로 인한 충돌이 발생했습니다. 다시 시도해주세요.", HttpStatus.CONFLICT),

    // 상품 관련
    PRODUCT_NOT_FOUND("PRODUCT_NOT_FOUND", "상품을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    OUT_OF_STOCK("OUT_OF_STOCK", "재고가 부족합니다.", BAD_REQUEST),
    PRODUCT_INACTIVE("PRODUCT_INACTIVE", "판매 중단된 상품입니다.", BAD_REQUEST),
    INSUFFICIENT_STOCK("INSUFFICIENT_STOCK", "재고가 부족합니다.", BAD_REQUEST),

    // 주문 관련
    ORDER_NOT_FOUND("ORDER_NOT_FOUND", "주문을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    ORDER_ALREADY_PAID("ORDER_ALREADY_PAID", "이미 결제가 완료된 주문입니다.", HttpStatus.CONFLICT),
    ORDER_AMOUNT_MISMATCH("ORDER_AMOUNT_MISMATCH", "주문 금액이 일치하지 않습니다.", BAD_REQUEST),
    INVALID_ORDER_STATUS("INVALID_ORDER_STATUS", "주문 상태가 올바르지 않습니다.", BAD_REQUEST),
    ORDER_ITEMS_EMPTY("ORDER_ITEMS_EMPTY", "주문 상품은 최소 1개 이상이어야 합니다.", BAD_REQUEST),

    // 결제 관련
    PAYMENT_FAILED("PAYMENT_FAILED", "결제 처리 중 오류가 발생했습니다.", INTERNAL_SERVER_ERROR),
    PAYMENT_TIMEOUT("PAYMENT_TIMEOUT", "결제 시간이 초과되었습니다.", INTERNAL_SERVER_ERROR),

    // 쿠폰 관련
    COUPON_NOT_FOUND("COUPON_NOT_FOUND", "쿠폰을 찾을 수 없습니다.", HttpStatus.NOT_FOUND),
    COUPON_EXHAUSTED("COUPON_EXHAUSTED", "선착순 쿠폰이 모두 소진되었습니다.", HttpStatus.CONFLICT),
    COUPON_EXPIRED("COUPON_EXPIRED", "쿠폰이 만료되었습니다.", BAD_REQUEST),
    COUPON_ALREADY_ISSUED("COUPON_ALREADY_ISSUED", "이미 발급받은 쿠폰입니다.", HttpStatus.CONFLICT),
    COUPON_ALREADY_USED("COUPON_ALREADY_USED", "이미 사용된 쿠폰입니다.", HttpStatus.CONFLICT),
    MINIMUM_ORDER_AMOUNT_NOT_MET("MINIMUM_ORDER_AMOUNT_NOT_MET", "최소 주문 금액을 만족하지 않습니다.", BAD_REQUEST),
    COUPON_NOT_APPLICABLE("COUPON_NOT_APPLICABLE", "적용할 수 없는 쿠폰입니다.", BAD_REQUEST),
    // 쿠폰마다 발급 방식(동기·비동기)이 정해져 있다. 다른 경로로 요청하면 거절한다
    COUPON_ISSUE_TYPE_MISMATCH("COUPON_ISSUE_TYPE_MISMATCH", "이 쿠폰은 요청한 방식으로 발급할 수 없습니다.", BAD_REQUEST),
    // 비동기 발급 요청 ID가 없음 (과거에는 IllegalArgumentException이라 400이었다)
    COUPON_REQUEST_NOT_FOUND("COUPON_REQUEST_NOT_FOUND", "쿠폰 발급 요청을 찾을 수 없습니다.", HttpStatus.NOT_FOUND);

    private final String code;
    private final String message;
    private final HttpStatus httpStatus;
}
