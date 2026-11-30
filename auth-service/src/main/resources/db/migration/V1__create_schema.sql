-- The schema as Hibernate created it before Flyway (ddl-auto: update), constraint names included.
-- Databases from that time already have these tables: Flyway baselines them at version 1 instead of
-- running this script (spring.flyway.baseline-on-migrate). So never edit this file; change the
-- schema in a new migration (V2__..., V3__...), which runs on every database.

create table user (
    id       bigint       not null auto_increment,
    name     varchar(255) not null,
    email    varchar(255) not null,
    password varchar(255) not null,
    role     varchar(20)  not null default 'CUSTOMER',
    primary key (id)
) engine = InnoDB;

alter table user add constraint UKob8kqyqqgmefl0aco34akdtpe unique (email);
