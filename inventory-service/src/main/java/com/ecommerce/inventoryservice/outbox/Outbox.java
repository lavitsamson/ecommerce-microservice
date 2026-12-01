package com.ecommerce.inventoryservice.outbox;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/**
 * Transactional outbox: queues a Kafka message as a row in the caller's transaction. If the
 * transaction rolls back, the message is gone too; if it commits, {@link OutboxRelay} delivers it,
 * even when Kafka was down at the time (at least once: consumers must be idempotent).
 */
@Component
@RequiredArgsConstructor
public class Outbox {

    static final String TRACEPARENT = "traceparent";

    private final OutboxRepository repository;
    private final ObjectMapper json;
    private final ObjectProvider<Tracer> tracer;
    private final ObjectProvider<Propagator> propagator;

    /** Must run inside the transaction that makes the change the message announces. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String topic, String key, String eventType, Object payload) {
        repository.save(OutboxEvent.builder()
                .topic(topic)
                .key(key)
                .eventType(eventType)
                .payload(json.writeValueAsString(payload))
                .createdAt(Instant.now())
                .traceparent(currentTraceparent())
                .build());
    }

    /** The current trace context in W3C form, or null if no span is active (or tracing is off). */
    private String currentTraceparent() {
        Tracer currentTracer = tracer.getIfAvailable();
        Propagator currentPropagator = propagator.getIfAvailable();
        Span span = currentTracer != null ? currentTracer.currentSpan() : null;
        if (span == null || currentPropagator == null) {
            return null;
        }
        Map<String, String> carrier = new HashMap<>();
        currentPropagator.inject(span.context(), carrier, Map::put);
        return carrier.get(TRACEPARENT);
    }
}
