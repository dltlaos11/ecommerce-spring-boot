-- Outbox 발행 점유 시각
--
-- 과거 발행기는 "PENDING 행을 잠근 트랜잭션 안에서 Kafka로 전송"했다. 전송을 기다리는 동안(최대 3초)
-- DB 커넥션과 행 잠금을 쥐고 있었다. 이제 짧은 트랜잭션으로 행을 점유(locked_until)만 하고 커밋한 뒤,
-- 트랜잭션 밖에서 전송한다. 발행기가 죽으면 점유 시각이 지나 다른 발행기가 다시 가져간다.

alter table outbox_events add column locked_until datetime(6);
