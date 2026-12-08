package kr.hhplus.be.server.common.lock;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.RedisException;
import org.springframework.stereotype.Component;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

/**
 * 분산락 서비스
 * Redisson을 사용한 안전한 분산락 구현
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DistributedLockService {

    private final RedissonClient redissonClient;

    /**
     * 키 목록에 해당하는 락을 모두 획득한다. 하나라도 실패하면 아무것도 잡지 않는다.
     *
     * 키가 여러 개면 Redisson MultiLock을 쓴다. MultiLock은 일부만 잡힌 상태로 끝나지 않도록
     * 실패 시 이미 잡은 락을 풀어준다. 호출자는 키를 정렬해서 넘겨 획득 순서를 고정한다.
     *
     * @return 획득한 락 (해제 시 그대로 넘겨야 함). 대기 시간 내에 못 잡으면 null
     */
    public RLock tryLockAll(List<String> keys, long waitTime, long leaseTime) {
        RLock lock = keys.size() == 1
                ? redissonClient.getLock(keys.get(0))
                : redissonClient.getMultiLock(keys.stream()
                        .map(redissonClient::getLock)
                        .toArray(RLock[]::new));
        try {
            if (lock.tryLock(waitTime, leaseTime, TimeUnit.MILLISECONDS)) {
                log.debug("분산락 획득 성공: {}", keys);
                return lock;
            }
            log.warn("분산락 획득 실패 (타임아웃): {}", keys);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.error("분산락 획득 중 인터럽트 발생: {}", keys, e);
            return null;
        } catch (RedisException e) {
            // Redis 장애가 "응답 없음"이면 tryLock이 타임아웃 후 false를 주지만, "연결 끊김"을 Redisson이 이미 알면
            // 즉시 예외를 던진다. 과거에는 이 예외가 그대로 새어 나가 500이 됐다(실측: 같은 장애 중 주문은 503, 충전은 500).
            // 어느 쪽이든 "락을 못 잡음"이므로 같은 예외(503, 재시도 가능)로 맞춘다.
            log.warn("분산락 획득 실패 (Redis 오류): {}, cause={}", keys, e.getMessage());
            throw new DistributedLockException("분산락 획득 실패 (Redis 오류): " + keys, e);
        }
    }

    /**
     * {@link #tryLockAll}로 획득한 락을 해제한다.
     *
     * leaseTime이 지나 락이 이미 자동 해제된 경우 IllegalMonitorStateException이 나는데,
     * 비즈니스 로직은 이미 끝났으므로 예외를 전파하지 않고 경고만 남긴다.
     */
    public void unlock(RLock lock, List<String> keys) {
        try {
            lock.unlock();
            log.debug("분산락 해제 성공: {}", keys);
        } catch (IllegalMonitorStateException e) {
            log.warn("이미 해제된 락 (leaseTime 초과로 자동 해제됐을 수 있음): {}", keys);
        } catch (Exception e) {
            log.error("분산락 해제 중 오류 발생: {}", keys, e);
        }
    }

    /**
     * 락 상태 확인
     */
    public boolean isLocked(String key) {
        return redissonClient.getLock(key).isLocked();
    }
}
