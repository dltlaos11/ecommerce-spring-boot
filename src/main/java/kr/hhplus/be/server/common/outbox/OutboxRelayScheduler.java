package kr.hhplus.be.server.common.outbox;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * Outbox 발행기를 주기적으로 실행한다 (폴링 방식).
 *
 * @EnableScheduling 대신 전용 스레드를 쓴다. 스케줄링을 켜면 아무도 넣지 않는 Redis 대기열을 꺼내던
 * 옛 발급 워커(CouponIssueWorker)가 함께 깨어나기 때문이다. 워커를 정리한 뒤 @Scheduled로 바꿀 수 있다.
 *
 * 폴링 주기만큼 이벤트가 늦어진다(기본 500ms). 지연과 DB 조회 부하를 더 줄여야 하면 CDC(Debezium)로 바꾼다.
 */
@Slf4j
@Component
@Profile("!test") // 테스트에는 브로커가 없다. 발행 로직은 OutboxRelay를 직접 호출해 검증한다
@RequiredArgsConstructor
public class OutboxRelayScheduler implements SmartLifecycle {

    private static final Duration SENT_RETENTION = Duration.ofDays(7);

    private final OutboxRelay outboxRelay;

    @Value("${app.outbox.relay.interval-ms:500}")
    private long intervalMs;

    private ScheduledExecutorService executor;
    private volatile boolean running;

    @Override
    public void start() {
        executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
            Thread thread = new Thread(runnable, "outbox-relay");
            thread.setDaemon(true);
            return thread;
        });
        executor.scheduleWithFixedDelay(this::relay, intervalMs, intervalMs, TimeUnit.MILLISECONDS);
        executor.scheduleWithFixedDelay(this::cleanUp, 1, 60, TimeUnit.MINUTES);
        running = true;
        log.info("🔁 Outbox 발행기 시작: 주기 {}ms", intervalMs);
    }

    @Override
    public void stop() {
        running = false;
        if (executor != null) {
            executor.shutdown();
            try {
                executor.awaitTermination(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    /**
     * 한 번에 한 묶음씩, 남은 게 있으면 바로 이어서 보낸다. 예외가 새면 스케줄이 멈추므로 여기서 잡는다.
     */
    private void relay() {
        try {
            while (running && outboxRelay.relayBatch() == OutboxRelay.BATCH_SIZE) {
                // 묶음이 꽉 찼으면 밀린 이벤트가 더 있으므로 주기를 기다리지 않는다
            }
        } catch (Exception e) {
            log.error("Outbox 발행기 오류", e);
        }
    }

    private void cleanUp() {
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
