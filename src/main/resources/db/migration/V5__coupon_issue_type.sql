-- 쿠폰마다 발급 방식을 정한다: SYNC(즉시 DB 발급) / ASYNC(Redis 선착순 → Kafka → DB)
--
-- 과거에는 같은 쿠폰을 두 경로에서 발급할 수 있었다. 동기 경로는 Redis의 "발급받은 사람" 목록(coupon:issued:{id})에
-- 기록하지 않으므로, 동기로 받은 사용자가 비동기로 다시 요청하면 Redis 게이트를 통과해 재고만 줄었다.
-- 컨슈머는 이를 재전달로 보고 되돌리지 않아 Redis 재고가 실제보다 적어졌다(실측: 실제 남은 199, Redis 198).
-- 기존 쿠폰은 동기로 둔다.

alter table coupons
    add column issue_type varchar(20) not null default 'SYNC',
    add constraint chk_coupons_issue_type check (issue_type in ('SYNC', 'ASYNC'));
