-- One row per order: the outcome of its payment.
create table payment (
    id                 bigint        not null auto_increment,
    order_number       varchar(64)   not null,
    user_id            varchar(64),
    amount             decimal(19,2),
    status             enum ('CANCELLED','CAPTURED','DECLINED','REFUNDED') not null,
    reason             varchar(255),
    provider_reference varchar(64),
    created_at         datetime(6)   not null,
    updated_at         datetime(6)   not null,
    primary key (id)
) engine = InnoDB;

alter table payment add constraint UK_payment_order_number unique (order_number);
-- "My payments" would look up by user.
create index IX_payment_user on payment (user_id);

-- Transactional outbox: Kafka messages are stored here in the same transaction as the change they
-- announce, and OutboxRelay sends them in id order and deletes them once Kafka has acknowledged.
-- traceparent: the trace context of the transaction that wrote the message, so the relay sends it
-- as part of the same trace.
create table outbox_event (
    id          bigint       not null auto_increment,
    topic       varchar(128) not null,
    message_key varchar(64)  not null,
    event_type  varchar(64)  not null,
    payload     text         not null,
    created_at  datetime(6)  not null,
    traceparent varchar(64),
    primary key (id)
) engine = InnoDB;
