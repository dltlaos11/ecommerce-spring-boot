package kr.hhplus.be.server.coupon.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

/**
 * 비동기 쿠폰 발급 요청 DTO
 */
@Schema(description = "비동기 쿠폰 발급 요청")
public record AsyncCouponIssueRequest(
    @NotNull(message = "사용자 ID는 필수입니다.")
    @Schema(description = "사용자 ID", example = "1")
    Long userId,

    @NotNull(message = "쿠폰 ID는 필수입니다.")
    @Schema(description = "쿠폰 ID", example = "1")
    Long couponId
) {
}
