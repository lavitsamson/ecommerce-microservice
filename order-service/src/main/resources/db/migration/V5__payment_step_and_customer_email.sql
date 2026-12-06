-- The payment step of the saga: an order waits for payment-service between the stock reservation
-- and its confirmation.
alter table t_orders modify status enum ('AWAITING_PAYMENT','CANCELLED','CONFIRMED','PENDING') not null;

-- Where notification-service sends the customer's emails (the token's email claim when the order
-- was placed). Null for orders placed before this column existed: they get no emails.
alter table t_orders add column user_email varchar(255);
