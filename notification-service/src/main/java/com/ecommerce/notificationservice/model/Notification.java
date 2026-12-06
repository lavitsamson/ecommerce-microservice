package com.ecommerce.notificationservice.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * An email sent about an order. Unique per order and status, so a redelivered event is not emailed
 * twice. The address is not stored: the order number is enough to find out what was sent.
 */
@Entity
@Table(name = "notification",
        uniqueConstraints = @UniqueConstraint(name = "UK_notification_order_status", columnNames = {"order_number", "order_status"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class Notification {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 64)
    private String orderNumber;

    /** The order status the email announced (CONFIRMED or CANCELLED). */
    @Column(nullable = false, length = 16)
    private String orderStatus;

    @Column(nullable = false)
    private String subject;

    @Column(nullable = false)
    private Instant sentAt;
}
