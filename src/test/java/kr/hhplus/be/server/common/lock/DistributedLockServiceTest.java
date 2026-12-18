package kr.hhplus.be.server.common.lock;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.redisson.client.WriteRedisConnectionException;

import kr.hhplus.be.server.common.exception.ErrorCode;

@ExtendWith(MockitoExtension.class)
@DisplayName("분산락 서비스: 락을 못 잡는 경우")
class DistributedLockServiceTest {

    @Mock
    private RedissonClient redissonClient;
    @Mock
    private RLock lock;

    @InjectMocks
    private DistributedLockService lockService;

    @Test
    @DisplayName("대기 시간 안에 못 잡으면 null (Aspect가 503 예외로 바꾼다)")
    void 대기_시간_초과는_null() throws Exception {
        when(redissonClient.getLock("ecommerce:user:1")).thenReturn(lock);
        when(lock.tryLock(eq(3000L), anyLong(), eq(TimeUnit.MILLISECONDS))).thenReturn(false);

        assertThat(lockService.tryLockAll(List.of("ecommerce:user:1"), 3000L, -1L)).isNull();
    }

    @Test
    @DisplayName("Redis 연결이 끊겨 Redisson이 예외를 던져도 락 획득 실패(503)로 바꾼다 - 과거에는 500으로 새어 나갔다")
    void Redis_연결_오류는_락_획득_실패로_바꾼다() throws Exception {
        when(redissonClient.getLock("ecommerce:user:1")).thenReturn(lock);
        when(lock.tryLock(eq(3000L), anyLong(), eq(TimeUnit.MILLISECONDS)))
                .thenThrow(new WriteRedisConnectionException("Unable to write command into connection!"));

        assertThatThrownBy(() -> lockService.tryLockAll(List.of("ecommerce:user:1"), 3000L, -1L))
                .isInstanceOf(DistributedLockException.class)
                .satisfies(e -> assertThat(((DistributedLockException) e).getErrorCode())
                        .isEqualTo(ErrorCode.LOCK_ACQUISITION_FAILED));
    }
}
