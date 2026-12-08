package kr.hhplus.be.server.ranking.application;

import java.time.LocalDate;

import kr.hhplus.be.server.common.annotation.UseCase;
import kr.hhplus.be.server.ranking.service.ProductRankingService;
import lombok.RequiredArgsConstructor;

/**
 * 지정한 날짜의 일간 랭킹 삭제 (관리자, 검증 후 정리용)
 */
@UseCase
@RequiredArgsConstructor
public class ClearRankingUseCase {

    private final ProductRankingService rankingService;

    public void execute(LocalDate date) {
        rankingService.clearRankingData(date);
    }
}
