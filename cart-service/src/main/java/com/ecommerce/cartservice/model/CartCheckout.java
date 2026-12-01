package com.ecommerce.cartservice.model;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * An order whose items were removed from the cart. The unique order number makes the removal
 * idempotent: a redelivered order-placed event does not remove the items a second time.
 */
@Entity
@Table(name = "cart_checkout")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@AllArgsConstructor
@Builder
public class CartCheckout {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String orderNumber;

    @Column(nullable = false, length = 64)
    private String userId;

    @Column(nullable = false)
    private Instant processedAt;
}
