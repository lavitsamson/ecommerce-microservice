package com.ecommerce.inventoryservice.outbox;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;

/**
 * Transactional outbox: queues a Kafka message as a row in the caller's transaction. If the
 * transaction rolls back, the message is gone too; if it commits, {@link OutboxRelay} delivers it,
 * even when Kafka was down at the time (at least once: consumers must be idempotent).
 */
@Component
@RequiredArgsConstructor
public class Outbox {

    private final OutboxRepository repository;
    private final ObjectMapper json;

    /** Must run inside the transaction that makes the change the message announces. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(String topic, String key, String eventType, Object payload) {
        repository.save(OutboxEvent.builder()
                .topic(topic)
                .key(key)
                .eventType(eventType)
                .payload(json.writeValueAsString(payload))
                .createdAt(Instant.now())
                .build());
    }
}
