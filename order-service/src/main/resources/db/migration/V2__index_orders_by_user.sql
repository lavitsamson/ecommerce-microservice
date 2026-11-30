-- "My orders" (GET /api/order) filters by user and sorts by date, newest first
-- (findByUserIdOrderByOrderDateDesc). Without this index every request scans the whole table.
create index idx_orders_user_date on t_orders (user_id, order_date);
