package com.ecommerce.inventoryservice.outbox;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.mapping.AbstractJavaTypeMapper;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Sends outbox rows to Kafka in the order they were written, and deletes each row once Kafka has
 * acknowledged it. A failed send stops the batch: the row and everything after it stay and are
 * retried on the next run, so messages for one key are never reordered. A crash between the send
 * and the delete sends the message again (at least once).
 * <p>
 * Order holds per key, which is all Kafka guarantees anyway: rows for the same key are written by
 * transactions that follow each other (the replies for one order come from one partition, which
 * is handled one message at a time), so their ids are in that order.
 * <p>
 * Each message is sent in a span that continues the trace of the transaction that wrote it, so the
 * Kafka producer span, and everything the consumers do, joins that trace. Metrics:
 * {@code outbox.pending} (rows waiting) and {@code outbox.send.failures}.
 */
@Component
@Slf4j
public class OutboxRelay {

    static final int BATCH_SIZE = 100;
    private static final long SEND_TIMEOUT_SECONDS = 10;

    private final OutboxRepository repository;
    private final KafkaTemplate<String, String> kafkaTemplate;
    private final TransactionTemplate transaction;
    private final Tracer tracer;
    private final Propagator propagator;
    private final Counter failures;

    public OutboxRelay(OutboxRepository repository, KafkaTemplate<String, String> kafkaTemplate,
                       PlatformTransactionManager transactionManager, ObjectProvider<Tracer> tracer,
                       ObjectProvider<Propagator> propagator, MeterRegistry meters) {
        this.repository = repository;
        this.kafkaTemplate = kafkaTemplate;
        this.transaction = new TransactionTemplate(transactionManager);
        // READ COMMITTED takes no gap locks, so the locked batch never blocks business transactions
        // that insert new outbox rows while messages are being sent.
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.tracer = tracer.getIfAvailable(() -> Tracer.NOOP);
        this.propagator = propagator.getIfAvailable(() -> Propagator.NOOP);
        Gauge.builder("outbox.pending", repository, OutboxRepository::count)
                .description("Messages in the outbox, not yet acknowledged by Kafka")
                .strongReference(true)
                .register(meters);
        this.failures = Counter.builder("outbox.send.failures")
                .description("Outbox messages Kafka did not accept (retried on the next run)")
                .register(meters);
    }

    @Scheduled(fixedDelayString = "${outbox.poll-interval-ms:250}")
    public void relay() {
        Integer sent;
        do {
            sent = transaction.execute(status -> sendBatch());
        } while (sent != null && sent == BATCH_SIZE);
    }

    /** @return how many rows were sent and deleted; fewer than {@link #BATCH_SIZE} means stop for now */
    int sendBatch() {
        List<OutboxEvent> batch = repository.findTop100ByOrderByIdAsc();
        int sent = 0;
        for (OutboxEvent event : batch) {
            if (!send(event)) {
                return -1;
            }
            repository.delete(event);
            sent++;
        }
        return sent;
    }

    private boolean send(OutboxEvent event) {
        ProducerRecord<String, String> record = new ProducerRecord<>(event.getTopic(), event.getKey(), event.getPayload());
        record.headers().add(AbstractJavaTypeMapper.DEFAULT_CLASSID_FIELD_NAME,
                event.getEventType().getBytes(StandardCharsets.UTF_8));
        Span span = startSpan(event);
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            kafkaTemplate.send(record).get(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            span.error(e);
            return false;
        } catch (Exception e) {
            failures.increment();
            span.error(e);
            log.warn("Could not send outbox message {} ({} to {}), will retry: {}",
                    event.getId(), event.getEventType(), event.getTopic(), e.getMessage());
            return false;
        } finally {
            span.end();
        }
    }

    /** A child of the stored trace context, or a new trace if the message was written outside one. */
    private Span startSpan(OutboxEvent event) {
        Span.Builder builder = event.getTraceparent() != null
                ? propagator.extract(Map.of(Outbox.TRACEPARENT, event.getTraceparent()), Map::get)
                : tracer.spanBuilder();
        return builder.name("outbox relay")
                .tag("outbox.event.type", event.getEventType())
                .tag("outbox.topic", event.getTopic())
                .start();
    }
}
