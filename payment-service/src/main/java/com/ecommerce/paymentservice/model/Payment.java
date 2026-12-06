package com.ecommerce.paymentservice.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The payment for one order. The unique order number makes both consumers idempotent: a redelivered
 * payment request never charges twice, and a redelivered cancellation never refunds twice.
 */
@Entity
@Table(name = "payment")
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class Payment {

    /**
     * CAPTURED: charged. DECLINED: the provider refused, nothing charged. REFUNDED: charged, then paid
     * back (order cancelled). CANCELLED: the order was cancelled before its payment was requested, so
     * a late request is refused instead of charged.
     */
    public enum Status { CAPTURED, DECLINED, REFUNDED, CANCELLED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String orderNumber;

    /** The customer; null for a CANCELLED record, made before any request arrived. */
    @Column(length = 64)
    private String userId;

    /** null for a CANCELLED record. */
    @Column(precision = 19, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    /** Why the payment was declined or cancelled; null otherwise. */
    private String reason;

    /** The provider's id of the charge, needed for a refund; null if nothing was charged. */
    @Column(length = 64)
    private String providerReference;

    @Column(nullable = false)
    private Instant createdAt;

    @Column(nullable = false)
    private Instant updatedAt;
}
