-- 깨지면 안 되는 불변식을 DB가 보장한다 (MySQL 8.0.16+는 CHECK를 실제로 검사한다)
--
-- 지금은 조건부 원자적 UPDATE("재고가 충분할 때만 줄여라" 등)가 이 규칙들을 지킨다. 하지만 그것은 애플리케이션의 규칙이라,
-- 다른 코드 경로나 수동 SQL이 우회하면 아무도 막지 못한다. UNIQUE처럼 스키마 제약만이 우회할 수 없는 보장이다.
--
-- 바뀔 수 있는 비즈니스 정책(1회 충전 한도, 보유 한도 등)은 넣지 않고, 어떤 정책에서도 참이어야 하는 것만 넣는다.

alter table products
    add constraint chk_products_stock_non_negative check (stock_quantity >= 0),
    add constraint chk_products_price_non_negative check (price >= 0);

alter table user_balances
    add constraint chk_user_balances_non_negative check (balance >= 0);

alter table coupons
    add constraint chk_coupons_issued_within_total check (issued_quantity >= 0 and issued_quantity <= total_quantity);

alter table order_items
    add constraint chk_order_items_quantity_positive check (quantity > 0);
