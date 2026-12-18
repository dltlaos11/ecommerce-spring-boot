package kr.hhplus.be.server.common.config;

import java.time.Clock;
import java.time.ZoneId;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 날짜 경계의 기준 시간대 (기본 Asia/Seoul)
 *
 * 랭킹의 "오늘"과 인기 상품의 "최근 N일"은 서비스 지역(한국)의 달력을 따라야 한다. 과거에는 LocalDate.now()라
 * JVM 기본 시간대를 따랐고, 운영 서버가 UTC면 일간 랭킹이 한국 시간 오전 9시에 바뀌었다(그 전까지 전날 키를 조회).
 * JVM 전역 시간대(user.timezone)는 영향 범위가 커서 바꾸지 않고, 날짜 경계가 의미 있는 곳만 이 Clock을 쓴다.
 * 테스트에서는 고정 Clock으로 바꿔 자정 경계를 검증한다.
 */
@Configuration
public class TimeConfig {

    @Bean
    public Clock clock(@Value("${app.time-zone:Asia/Seoul}") String timeZone) {
        return Clock.system(ZoneId.of(timeZone));
    }
}
