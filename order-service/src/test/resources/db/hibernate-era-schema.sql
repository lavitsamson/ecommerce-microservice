-- Schema exactly as Hibernate (ddl-auto: update) created it before Flyway, for FlywayBaselineTest.
-- Generated with jakarta.persistence.schema-generation from the entities on 2026-11-30.
create table t_order_line_items (price decimal(19,2) not null, quantity integer not null, id bigint not null auto_increment, sku_code varchar(64) not null, primary key (id)) engine=InnoDB;
create table t_orders (total_amount decimal(19,2) not null, id bigint not null auto_increment, order_date datetime(6) not null, order_number varchar(64) not null, user_id varchar(64) not null, status_reason varchar(255), status enum ('CANCELLED','CONFIRMED','PENDING') not null, primary key (id)) engine=InnoDB;
create table t_orders_order_line_items_list (order_id bigint not null, order_line_items_list_id bigint not null) engine=InnoDB;
alter table t_orders add constraint UK1bcd9fw599xfusxxh4devg0qy unique (order_number);
alter table t_orders_order_line_items_list add constraint UKnqpoocsk2utvq7va8bgth1mj9 unique (order_line_items_list_id);
alter table t_orders_order_line_items_list add constraint FK1qq155yd0omg8y9in6526bhaj foreign key (order_line_items_list_id) references t_order_line_items (id);
alter table t_orders_order_line_items_list add constraint FK3wdgw7hxmodjqfulfaymc8aof foreign key (order_id) references t_orders (id);
