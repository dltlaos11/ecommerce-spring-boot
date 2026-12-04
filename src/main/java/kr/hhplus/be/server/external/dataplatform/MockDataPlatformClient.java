package kr.hhplus.be.server.external.dataplatform;

import java.util.Random;
import java.util.UUID;

import org.springframework.stereotype.Component;

import kr.hhplus.be.server.common.event.DomainEvent;
import lombok.extern.slf4j.Slf4j;

/**
 * 외부 데이터 플랫폼 Mock
 *
 * 실제 플랫폼이 없어 네트워크 지연(100~300ms)만 흉내 낸다.
 * 과거에는 2% 확률로 실패를 흉내 냈는데, 호출하던 경로가 실패를 로그만 남기고 버려
 * 정상 주문이 실제로 누락됐다(주문 50건 중 48건만 전송). 장애 상황은 테스트에서 의도적으로 만든다.
 */
@Slf4j
@Component
public class MockDataPlatformClient implements DataPlatformClient {

    private final Random random = new Random();

    @Override
    public DataPlatformResponse sendEventData(DomainEvent event) {
        try {
            Thread.sleep(100 + random.nextInt(200));

            String messageId = UUID.randomUUID().toString();
            log.info("📊 데이터 플랫폼 전송 성공 - messageId: {}, eventType: {}, eventId: {}, aggregateId: {}",
                    messageId, event.getEventType(), event.getEventId(), event.getAggregateId());
            return DataPlatformResponse.success(messageId);

        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return DataPlatformResponse.failure("전송 중 인터럽트 발생");
        }
    }
}
