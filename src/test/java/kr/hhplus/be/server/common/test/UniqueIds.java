package kr.hhplus.be.server.common.test;

import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 테스트용 고유 ID (JVM 안에서 겹치지 않음)
 *
 * 통합 테스트 클래스들이 컨텍스트와 DB를 공유하므로, 테스트가 만드는 사용자 ID가 서로 겹치지 않아야 한다.
 * 고정 ID를 쓰는 테스트(1, 9501, 9801 등)와 겹치지 않도록 1천만 이상에서 시작하고, 실행마다 시작값을 달리 한다.
 */
public final class UniqueIds {

    private static final AtomicLong USER_IDS =
            new AtomicLong(ThreadLocalRandom.current().nextLong(10_000_000L, 900_000_000L));

    private UniqueIds() {
    }

    public static long nextUserId() {
        return USER_IDS.incrementAndGet();
    }

    /**
     * 연속된 사용자 ID size개를 예약하고 첫 ID를 돌려준다 (first ~ first + size - 1)
     */
    public static long nextUserIdBlock(int size) {
        return USER_IDS.getAndAdd(size) + 1;
    }
}
