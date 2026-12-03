-- 초기 스키마
--
-- 엔티티에서 Hibernate가 생성하던 DDL을 그대로 옮겼다 (컬럼 순서만 읽기 좋게 정리).
-- 이후 스키마 변경은 이 파일을 고치지 않고 V2__*.sql 같은 새 파일로 추가한다.
-- 엔티티와 이 스크립트가 어긋나면 기동 시 ddl-auto=validate가 실패한다.

create table products (
    id             bigint        not null auto_increment,
    name           varchar(255)  not null,
    price          decimal(10,2) not null,
    stock_quantity integer       not null,
    created_at     datetime(6)   not null,
    updated_at     datetime(6)   not null,
    primary key (id)
) engine=InnoDB;

create table user_balances (
    id         bigint        not null auto_increment,
    user_id    bigint        not null,
    balance    decimal(15,2) not null,
    created_at datetime(6)   not null,
    updated_at datetime(6)   not null,
    primary key (id),
    -- 사용자당 잔액 행은 하나
    constraint idx_user_balances_user_id unique (user_id)
) engine=InnoDB;

create table balance_histories (
    id               bigint        not null auto_increment,
    user_id          bigint        not null,
    transaction_type enum ('ADJUSTMENT','CHARGE','PAYMENT','REFUND') not null,
    amount           decimal(15,2) not null,
    balance_after    decimal(15,2) not null,
    description      varchar(255),
    transaction_id   varchar(255),
    created_at       datetime(6)   not null,
    primary key (id)
) engine=InnoDB;

create index idx_balance_histories_user_created on balance_histories (user_id, created_at);
create index idx_balance_histories_transaction_id on balance_histories (transaction_id);

create table coupons (
    id                   bigint        not null auto_increment,
    name                 varchar(255)  not null,
    discount_type        enum ('FIXED','PERCENTAGE') not null,
    discount_value       decimal(10,2) not null,
    max_discount_amount  decimal(10,2),
    minimum_order_amount decimal(10,2),
    total_quantity       integer       not null,
    issued_quantity      integer       not null,
    expired_at           datetime(6),
    created_at           datetime(6)   not null,
    updated_at           datetime(6)   not null,
    primary key (id)
) engine=InnoDB;

create index idx_coupons_availability on coupons (expired_at, issued_quantity, total_quantity);

create table user_coupons (
    id         bigint      not null auto_increment,
    user_id    bigint      not null,
    coupon_id  bigint      not null,
    status     enum ('AVAILABLE','EXPIRED','USED') not null,
    used_at    datetime(6),
    created_at datetime(6) not null,
    updated_at datetime(6) not null,
    primary key (id),
    -- 사용자당 같은 쿠폰은 한 장. 중복 발급의 최종 방어선이다
    -- (비동기 발급 컨슈머는 이 제약 위반을 '이미 발급됨'으로 해석한다)
    constraint idx_user_coupon_unique unique (user_id, coupon_id)
) engine=InnoDB;

create index idx_user_coupons_user_status on user_coupons (user_id, status);

create table orders (
    id              bigint        not null auto_increment,
    order_number    varchar(255)  not null,
    user_id         bigint        not null,
    coupon_id       bigint,
    status          enum ('CANCELLED','COMPLETED','FAILED','PENDING') not null,
    total_amount    decimal(15,2) not null,
    discount_amount decimal(15,2),
    final_amount    decimal(15,2) not null,
    created_at      datetime(6)   not null,
    updated_at      datetime(6)   not null,
    primary key (id),
    constraint idx_orders_order_number unique (order_number)
) engine=InnoDB;

create index idx_orders_user_created on orders (user_id, created_at);

create table order_items (
    id            bigint        not null auto_increment,
    order_id      bigint        not null,
    product_id    bigint        not null,
    product_name  varchar(255)  not null,
    product_price decimal(10,2) not null,
    quantity      integer       not null,
    subtotal      decimal(15,2) not null,
    created_at    datetime(6)   not null,
    primary key (id)
) engine=InnoDB;

create index idx_order_items_order_id on order_items (order_id);
create index idx_order_items_product on order_items (product_id);
create index idx_order_items_created_product on order_items (created_at, product_id);

create table payments (
    id             bigint        not null auto_increment,
    order_id       bigint        not null,
    user_id        bigint        not null,
    payment_method enum ('BALANCE','BANK_TRANSFER','CARD') not null,
    status         enum ('CANCELLED','COMPLETED','FAILED','PENDING') not null,
    amount         decimal(15,2) not null,
    processed_at   datetime(6),
    created_at     datetime(6)   not null,
    updated_at     datetime(6)   not null,
    primary key (id),
    -- 주문당 결제는 하나
    constraint idx_payments_order_id unique (order_id)
) engine=InnoDB;

create index idx_payments_user_created on payments (user_id, created_at);
