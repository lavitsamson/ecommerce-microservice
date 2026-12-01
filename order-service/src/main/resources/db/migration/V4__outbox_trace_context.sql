-- The trace context of the transaction that wrote each outbox message, so the relay sends it as
-- part of the same trace (one trace per request in Zipkin, across Kafka).
alter table outbox_event add column traceparent varchar(64);
