package kr.hhplus.be.server.external.dataplatform;

import kr.hhplus.be.server.common.event.DomainEvent;

/**
 * 데이터 플랫폼 클라이언트 인터페이스
 *
 * 실제 구현에서는 HTTP 클라이언트로 외부 데이터 플랫폼과 연동한다.
 * 호출하는 곳은 Kafka 컨슈머(DataPlatformConsumer) 하나뿐이다.
 */
public interface DataPlatformClient {

    /**
     * 이벤트를 데이터 플랫폼으로 전송한다.
     *
     * eventId를 함께 보내므로, 외부 플랫폼이 중복 방지 키를 지원하면 그쪽에서도 중복을 걸러낼 수 있다.
     */
    DataPlatformResponse sendEventData(DomainEvent event);
}
