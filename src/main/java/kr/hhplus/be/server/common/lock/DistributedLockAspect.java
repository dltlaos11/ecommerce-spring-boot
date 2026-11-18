package kr.hhplus.be.server.common.lock;

import java.lang.reflect.Method;
import java.util.List;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.redisson.api.RLock;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;

/**
 * 분산락 AOP
 * @DistributedLock 어노테이션이 적용된 메서드에 대해 분산락을 적용한다.
 *
 * 실행 순서: 분산락 획득 → 트랜잭션 시작 → 비즈니스 로직 → 트랜잭션 커밋 → 분산락 해제
 * @Order(HIGHEST_PRECEDENCE): 같은 메서드에 @Transactional이 함께 붙어도
 * 락 Aspect가 항상 트랜잭션 프록시보다 바깥에서 동작하도록 순서를 강제한다.
 * (락이 커밋 전에 풀리면 다른 요청이 커밋 전 값을 읽어 lost update가 생긴다)
 */
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
@Slf4j
public class DistributedLockAspect {

    private final DistributedLockService lockService;

    // 어노테이션 파라미터 바인딩(@annotation(distributedLock) + 파라미터) 대신
    // MethodSignature에서 직접 조회: 동시 호출 시 JoinPointMatch 바인딩 실패를 방지
    @Around("@annotation(kr.hhplus.be.server.common.lock.DistributedLock)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        Method method = signature.getMethod();
        DistributedLock distributedLock = method.getAnnotation(DistributedLock.class);

        // 순서 안전장치: 락은 반드시 트랜잭션 바깥에서 먼저 잡아야 한다.
        // @Order는 "이 메서드에 걸린 Aspect끼리"의 순서만 보장한다. 호출하는 쪽이 이미 트랜잭션을 열고
        // 들어오면 락이 커밋 전에 풀려, 다른 요청이 커밋 전 값을 읽는다 (경고 없이 조용히 틀어짐).
        // 규칙만으로는 같은 종류의 실수를 두 번 겪었기 때문에, 어기면 즉시 실패하게 한다.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException(
                    "이미 열린 트랜잭션 안에서 분산락을 잡으려 했습니다. 락은 트랜잭션보다 먼저 잡아야 합니다 "
                            + "(락 해제가 커밋보다 먼저 일어남): " + joinPoint.getSignature().toShortString());
        }

        List<String> lockKeys = resolveLockKeys(joinPoint, distributedLock);

        RLock lock = lockService.tryLockAll(lockKeys, distributedLock.waitTime(), distributedLock.leaseTime());
        if (lock == null) {
            throw new DistributedLockException("분산락 획득 실패: " + lockKeys);
        }

        try {
            log.debug("분산락 AOP: 락 획득 성공, 비즈니스 로직 실행 시작 - {}", lockKeys);
            return joinPoint.proceed();
        } finally {
            lockService.unlock(lock, lockKeys);
            log.debug("분산락 AOP: 락 해제 완료 - {}", lockKeys);
        }
    }

    /**
     * 락 키 결정 (우선순위 순)
     * 1. 메서드 인자 중 Lockable 구현체 - 무상태 방식
     * 2. 어노테이션의 고정 key 값
     * 어느 것도 없으면 예외 - 조용히 전역 키로 퇴화하는 것을 방지 (fail-fast)
     *
     * 키를 정렬·중복 제거해 획득 순서를 고정한다. 주문 [1,2]와 [2,1]이 서로 반대 순서로
     * 락을 잡으면 서로를 영원히 기다리는 데드락이 생길 수 있기 때문이다.
     *
     * 과거에는 "대상 빈이 Lockable을 구현"하는 방식도 지원했으나, 싱글톤 빈 필드에
     * 요청 상태를 담게 만들어(동시 요청 간 덮어쓰기) 제거했다.
     */
    private List<String> resolveLockKeys(ProceedingJoinPoint joinPoint, DistributedLock distributedLock) {
        for (Object arg : joinPoint.getArgs()) {
            if (arg instanceof Lockable lockable) {
                List<String> keys = lockable.getLockKeys().stream().distinct().sorted().toList();
                if (keys.isEmpty()) {
                    throw new DistributedLockException(
                            "락 키가 비어 있습니다: " + joinPoint.getSignature().toShortString());
                }
                return keys;
            }
        }

        if (StringUtils.hasText(distributedLock.key())) {
            return List.of(distributedLock.key());
        }

        throw new DistributedLockException(
                "락 키를 결정할 수 없습니다. Lockable 인자 또는 key 속성이 필요합니다: "
                        + joinPoint.getSignature().toShortString());
    }
}
