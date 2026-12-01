package com.ecommerce.inventoryservice.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Outcome of a stock reservation for one order. The unique order number makes the
 * order-events consumer idempotent: a redelivered event never deducts (or puts back) stock twice.
 */
@Entity
@Table(name = "stock_reservation")
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class StockReservation {

    /** RESERVED: stock deducted. REJECTED: nothing deducted. RELEASED: deducted, then put back (order cancelled). */
    public enum Status { RESERVED, REJECTED, RELEASED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String orderNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private Status status;

    /** Why the reservation was rejected; null when reserved. */
    private String reason;

    @Column(nullable = false)
    private Instant createdAt;
}
