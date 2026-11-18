package kr.hhplus.be.server.common.lock;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 분산락 어노테이션
 * AOP를 통해 메서드 실행 전후로 분산락을 획득/해제한다.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface DistributedLock {
    
    /**
     * 락 키 (고정 키가 필요한 경우에만 사용)
     *
     * 키 결정 우선순위:
     * 1. 메서드 인자 중 Lockable 구현체 (무상태 - 권장). 키 이름은 LockKeys에 정의
     * 2. 이 속성의 고정 키
     * 인터페이스 기반 방식을 권장 (Spring EL 방식 지양)
     */
    String key() default "";
    
    /**
     * 락 대기 시간 (밀리초)
     * 기본값: 5초
     */
    long waitTime() default 5000L;
    
    /**
     * 락 리스 시간 (밀리초). 기본값 -1 = Redisson watchdog 사용
     *
     * -1이면 락을 쥔 동안 Redisson이 주기적으로(기본 10초) 만료를 연장하고,
     * 서버가 죽어 연장이 멈추면 30초 뒤 자동으로 풀린다.
     * 고정 시간을 주면 watchdog이 꺼져서, 처리가 그 시간을 넘기면 작업 도중 락이 풀리고
     * 다른 요청이 들어온다. 특별한 이유가 없으면 지정하지 않는다.
     */
    long leaseTime() default -1L;
}