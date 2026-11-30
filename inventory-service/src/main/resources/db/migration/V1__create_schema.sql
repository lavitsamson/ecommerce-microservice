-- The schema as Hibernate created it before Flyway (ddl-auto: update), constraint names included.
-- Databases from that time already have these tables: Flyway baselines them at version 1 instead of
-- running this script (spring.flyway.baseline-on-migrate). So never edit this file; change the
-- schema in a new migration (V2__..., V3__...), which runs on every database.

create table inventory (
    id       bigint      not null auto_increment,
    sku_code varchar(64) not null,
    quantity integer     not null,
    primary key (id)
) engine = InnoDB;

-- One row per order: makes the order-placed consumer idempotent.
create table stock_reservation (
    id           bigint      not null auto_increment,
    order_number varchar(64) not null,
    status       enum ('REJECTED','RESERVED') not null,
    reason       varchar(255),
    created_at   datetime(6) not null,
    primary key (id)
) engine = InnoDB;

alter table inventory add constraint UKsonruswknufn1wsvgreplmee unique (sku_code);
alter table stock_reservation add constraint UKffgu5398bk7k4cewnf5wd86un unique (order_number);
