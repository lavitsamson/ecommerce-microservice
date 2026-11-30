-- The schema as Hibernate created it before Flyway (ddl-auto: update), constraint names included.
-- Databases from that time already have these tables: Flyway baselines them at version 1 instead of
-- running this script (spring.flyway.baseline-on-migrate). So never edit this file; change the
-- schema in a new migration (V2__..., V3__...), which runs on every database.

create table cart (
    id      bigint      not null auto_increment,
    user_id varchar(64) not null,
    primary key (id)
) engine = InnoDB;

create table cart_item (
    id       bigint      not null auto_increment,
    cart_id  bigint      not null,
    sku_code varchar(64) not null,
    quantity integer     not null,
    primary key (id)
) engine = InnoDB;

alter table cart add constraint UK9emlp6m95v5er2bcqkjsw48he unique (user_id);
alter table cart_item add constraint UKin3w7lamxf0s8wxuxxlfxaue4 unique (cart_id, sku_code);
alter table cart_item add constraint FK1uobyhgl1wvgt1jpccia8xxs3 foreign key (cart_id) references cart (id);
