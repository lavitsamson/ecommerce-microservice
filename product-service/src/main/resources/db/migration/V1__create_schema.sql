-- The schema as Hibernate created it before Flyway (ddl-auto: update), constraint names included.
-- Databases from that time already have these tables: Flyway baselines them at version 1 instead of
-- running this script (spring.flyway.baseline-on-migrate). So never edit this file; change the
-- schema in a new migration (V2__..., V3__...), which runs on every database.

create table product (
    id          bigint        not null auto_increment,
    sku_code    varchar(64)   not null,
    name        varchar(255)  not null,
    description varchar(2000),
    price       decimal(19,2) not null,
    primary key (id)
) engine = InnoDB;

alter table product add constraint UKharu0u5r91581q2qxpovsw9kf unique (sku_code);
