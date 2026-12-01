-- Transactional outbox: Kafka messages are stored here in the same transaction as the change they
-- announce, and OutboxRelay sends them in id order and deletes them once Kafka has acknowledged.
create table outbox_event (
    id          bigint       not null auto_increment,
    topic       varchar(128) not null,
    message_key varchar(64)  not null,
    event_type  varchar(64)  not null,
    payload     text         not null,
    created_at  datetime(6)  not null,
    primary key (id)
) engine = InnoDB;

-- A reservation whose order was cancelled, with the stock put back.
alter table stock_reservation modify status enum ('REJECTED','RELEASED','RESERVED') not null;
