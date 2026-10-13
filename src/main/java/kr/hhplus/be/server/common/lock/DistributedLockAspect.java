package kr.hhplus.be.server.common.lock;

import java.lang.reflect.Method;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

/**
 * 분산락 AOP
 * @DistributedLock 어노테이션이 적용된 메서드에 대해 분산락을 적용한다.
 *
 * 실행 순서: 분산락 획득 → 트랜잭션 시작 → 비즈니스 로직 → 트랜잭션 커밋 → 분산락 해제
 * @Order(HIGHEST_PRECEDENCE): 같은 메서드에 @Transactional이 함께 붙어도
 * 락 Aspect가 항상 트랜잭션 프록시보다 바깥에서 동작하도록 순서를 강제한다.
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

        String lockKey = generateLockKey(joinPoint, distributedLock);
        
        boolean acquired = false;
        try {
            // 분산락 획득 시도
            acquired = lockService.tryLockWithTimeout(
                lockKey,
                distributedLock.waitTime(),
                distributedLock.leaseTime()
            );
            
            if (!acquired) {
                throw new DistributedLockException("분산락 획득 실패: " + lockKey);
            }
            
            log.debug("분산락 AOP: 락 획득 성공, 비즈니스 로직 실행 시작 - {}", lockKey);
            
            // 비즈니스 로직 실행
            return joinPoint.proceed();
            
        } finally {
            if (acquired) {
                lockService.releaseLock(lockKey);
                log.debug("분산락 AOP: 락 해제 완료 - {}", lockKey);
            }
        }
    }
    
    /**
     * 락 키 생성 (우선순위 순)
     * 1. 메서드 인자 중 Lockable 구현체 - 무상태 방식 (권장)
     * 2. 대상 빈의 Lockable 구현 - 레거시 방식 (싱글톤 상태 의존 주의)
     * 3. 어노테이션의 고정 key 값
     * 어느 것도 없으면 예외 - 조용히 전역 키로 퇴화하는 것을 방지 (fail-fast)
     */
    private String generateLockKey(ProceedingJoinPoint joinPoint, DistributedLock distributedLock) {
        // 1순위: 인자가 락 키를 직접 제공 (무상태)
        for (Object arg : joinPoint.getArgs()) {
            if (arg instanceof Lockable lockable) {
                return lockable.getLockKey();
            }
        }

        // 2순위: 대상 빈이 Lockable 구현 (레거시)
        Object target = joinPoint.getTarget();
        if (target instanceof Lockable lockable) {
            return lockable.getLockKey(joinPoint.getArgs());
        }

        // 3순위: 어노테이션의 고정 key
        if (StringUtils.hasText(distributedLock.key())) {
            return distributedLock.key();
        }

        throw new DistributedLockException(
                "락 키를 결정할 수 없습니다. Lockable 인자 또는 key 속성이 필요합니다: "
                        + joinPoint.getSignature().toShortString());
    }
}