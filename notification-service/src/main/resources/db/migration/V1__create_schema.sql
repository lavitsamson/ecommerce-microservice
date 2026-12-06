-- The emails sent, one per order and status: a redelivered event finds its row and is not emailed again.
create table notification (
    id           bigint       not null auto_increment,
    order_number varchar(64)  not null,
    order_status varchar(16)  not null,
    subject      varchar(255) not null,
    sent_at      datetime(6)  not null,
    primary key (id)
) engine = InnoDB;

alter table notification add constraint UK_notification_order_status unique (order_number, order_status);
