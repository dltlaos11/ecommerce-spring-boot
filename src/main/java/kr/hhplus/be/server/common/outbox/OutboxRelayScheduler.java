package kr.hhplus.be.server.common.outbox;

import java.time.Duration;
import java.time.LocalDateTime;

import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Outbox 발행기(OutboxRelay)를 주기적으로 깨운다 (폴링 방식).
 *
 * 역할 분리: 이 클래스는 "언제", OutboxRelay는 "무엇을"(점유 → Kafka 전송 → 기록).
 * 테스트에서는 이 스케줄러를 끄고 OutboxRelay를 직접 호출해 검증한다.
 *
 * 과거에는 @EnableScheduling을 켜면 아무도 넣지 않는 Redis 대기열을 꺼내던 옛 발급 워커가 함께 깨어나서,
 * 전용 스레드(SmartLifecycle + ScheduledExecutorService)를 직접 관리했다. 워커를 제거해 표준 방식으로 바꿨다.
 *
 * - fixedDelay: 이전 실행이 끝난 뒤 기다린다. fixedRate처럼 끝나기 전에 다음 실행이 쌓이지 않는다.
 * - 앱이 여러 대여도 OutboxRelay가 행 단위 SKIP LOCKED + 점유 시각으로 일을 나눠 가지므로 ShedLock이 필요 없다.
 * - 폴링 주기만큼 이벤트가 늦어진다(기본 500ms). 지연과 DB 조회 부하를 더 줄여야 하면 CDC(Debezium)로 바꾼다.
 */
@Slf4j
@Configuration
@EnableScheduling
@Profile("!test") // 테스트에는 브로커가 없다
@RequiredArgsConstructor
public class OutboxRelayScheduler {

    private static final Duration SENT_RETENTION = Duration.ofDays(7);

    private final OutboxRelay outboxRelay;

    /**
     * 한 번에 한 묶음씩, 묶음이 꽉 찼으면 밀린 이벤트가 더 있으므로 주기를 기다리지 않고 이어서 보낸다.
     */
    @Scheduled(fixedDelayString = "${app.outbox.relay.interval-ms:500}")
    public void relay() {
        try {
            while (outboxRelay.relayBatch() == OutboxRelay.BATCH_SIZE) {
                // 계속
            }
        } catch (Exception e) {
            // 예외가 새도 다음 주기는 실행되지만, 원인을 남긴다
            log.error("Outbox 발행기 오류", e);
        }
    }

    /**
     * 발행이 끝나고 7일이 지난 행을 지운다 (매시 정각).
     */
    @Scheduled(cron = "0 0 * * * *")
    public void cleanUp() {
        try {
            int deleted = outboxRelay.deleteSentBefore(LocalDateTime.now().minus(SENT_RETENTION));
            if (deleted > 0) {
                log.info("🧹 발행 완료 Outbox 정리: {}건", deleted);
            }
        } catch (Exception e) {
            log.error("Outbox 정리 오류", e);
        }
    }
}
