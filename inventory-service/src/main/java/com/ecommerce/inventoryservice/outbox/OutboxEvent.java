package com.ecommerce.inventoryservice.outbox;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * A Kafka message waiting to be sent. Written in the same transaction as the change it announces,
 * so the message exists if and only if the change committed; {@link OutboxRelay} sends it and
 * deletes the row.
 */
@Entity
@Table(name = "outbox_event")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 128)
    private String topic;

    @Column(name = "message_key", nullable = false, length = 64)
    private String key;

    /** Logical type id, sent in the {@code __TypeId__} header; consumers map it to their own class. */
    @Column(nullable = false, length = 64)
    private String eventType;

    /** The message body as JSON. */
    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    @Column(nullable = false)
    private Instant createdAt;

    /**
     * W3C trace context ({@code traceparent}) of the transaction that wrote the message, so the relay
     * can send it as part of the same trace; null if there was no trace.
     */
    @Column(length = 64)
    private String traceparent;
}
