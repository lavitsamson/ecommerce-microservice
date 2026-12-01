-- Orders placed from the cart whose items were removed from it: makes that removal idempotent when
-- order-service's event is delivered more than once.
create table cart_checkout (
    id           bigint      not null auto_increment,
    order_number varchar(64) not null,
    user_id      varchar(64) not null,
    processed_at datetime(6) not null,
    primary key (id)
) engine = InnoDB;

alter table cart_checkout add constraint uk_cart_checkout_order_number unique (order_number);
