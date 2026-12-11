package kr.hhplus.be.server.balance.controller;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import kr.hhplus.be.server.common.exception.ErrorCode;
import kr.hhplus.be.server.common.swagger.ApiErrorCodes;
import kr.hhplus.be.server.balance.application.ChargeBalanceCommand;
import kr.hhplus.be.server.balance.application.ChargeBalanceUseCase;
import kr.hhplus.be.server.balance.application.GetBalanceUseCase;
import kr.hhplus.be.server.balance.dto.BalanceHistoryResponse;
import kr.hhplus.be.server.balance.dto.BalanceResponse;
import kr.hhplus.be.server.balance.dto.ChargeBalanceRequest;
import kr.hhplus.be.server.balance.dto.ChargeBalanceResponse;
import kr.hhplus.be.server.common.response.CommonResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestController
@RequestMapping("/api/v1/users/{userId}/balance")
@Tag(name = "잔액 관리", description = "사용자 잔액 충전, 조회 및 이력 관리 API")
@RequiredArgsConstructor
public class BalanceController {

  private final GetBalanceUseCase getBalanceUseCase;
  private final ChargeBalanceUseCase chargeBalanceUseCase;

  @GetMapping
  @Operation(summary = "잔액 조회", description = """
      사용자의 현재 잔액을 조회합니다.

      충전 이력이 없는 사용자는 **행을 생성하지 않고** 0원을 반환합니다 (`lastUpdated`는 null).
      """)
  public CommonResponse<BalanceResponse> getUserBalance(
      @Parameter(description = "사용자 ID", example = "1", required = true) @PathVariable Long userId) {

    BalanceResponse balance = getBalanceUseCase.execute(userId);

    return CommonResponse.success(balance);
  }

  @PostMapping("/charge")
  @ResponseStatus(HttpStatus.CREATED)
  @Operation(summary = "잔액 충전", description = """
      사용자의 잔액을 충전합니다.

      **제약**: 1회 충전 최소 1,000원 / 최대 1,000,000원, 보유 한도 10,000,000원
      **동시성**: `ecommerce:user:{userId}` 분산락(주문 결제와 같은 키)으로 같은 사용자의 충전·결제를 직렬화하고, 잔액은 `UPDATE ... WHERE balance + 금액 <= 한도` 원자적 쿼리로 증가
      **원자성**: 잔액 갱신과 충전 이력 저장이 하나의 트랜잭션
      """)
  @ApiErrorCodes({ ErrorCode.INVALID_CHARGE_AMOUNT, ErrorCode.MAX_BALANCE_LIMIT_EXCEEDED, ErrorCode.LOCK_ACQUISITION_FAILED })
  public CommonResponse<ChargeBalanceResponse> chargeBalance(
      @Parameter(description = "사용자 ID", example = "1", required = true) @PathVariable Long userId,
      @Valid @RequestBody ChargeBalanceRequest request) {


    ChargeBalanceResponse response = chargeBalanceUseCase.execute(new ChargeBalanceCommand(userId, request.amount()));

    return CommonResponse.success(response);
  }

  /**
   * 잔액 변동 이력 조회
   */
  @GetMapping("/history")
  @Operation(summary = "잔액 변동 이력 조회", description = "사용자의 잔액 변동 이력을 조회합니다.")
  public CommonResponse<List<BalanceHistoryResponse>> getBalanceHistory(
      @Parameter(description = "사용자 ID", example = "1", required = true) @PathVariable Long userId,
      @Parameter(description = "조회할 이력 개수", example = "10") @RequestParam(defaultValue = "10") int limit) {

    log.info("잔액 이력 조회 요청: userId = {}, limit = {}", userId, limit);

    List<BalanceHistoryResponse> histories = getBalanceUseCase.executeHistoryQuery(userId, limit);

    return CommonResponse.success(histories);
  }
}