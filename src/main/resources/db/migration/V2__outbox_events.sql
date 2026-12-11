-- Outbox: 주문과 같은 트랜잭션으로 기록하고, 발행기(OutboxRelay)가 Kafka로 보낸다.
--
-- 과거에는 커밋 후 @Async 리스너가 바로 Kafka로 보냈다. 커밋과 발행 사이에 Kafka 장애나 앱 종료가 나면
-- 이벤트가 사라졌다(실측: Kafka 중지 상태에서 주문 10건 중 8건의 이벤트 유실).

create table outbox_events (
    id           bigint       not null auto_increment,
    event_id     varchar(64)  not null,
    event_type   varchar(100) not null,
    event_class  varchar(255) not null,  -- 발행 시 payload를 되살릴 타입 (컨슈머의 타입 헤더와 일치)
    aggregate_id varchar(100),
    payload      longtext     not null,
    status       enum ('PENDING','SENT') not null,
    attempts     integer      not null,
    last_error   varchar(500),
    created_at   datetime(6)  not null,
    sent_at      datetime(6),
    primary key (id),
    constraint uk_outbox_events_event_id unique (event_id)
) engine=InnoDB;

-- 발행기가 "PENDING을 오래된 순으로" 읽는다
create index idx_outbox_events_status_id on outbox_events (status, id);
