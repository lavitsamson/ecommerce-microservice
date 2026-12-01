package com.ecommerce.productservice.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;

/**
 * Catalogue entry. Stock is deliberately not stored here: inventory-service is the single
 * source of truth for quantities.
 */
@Entity
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class Product {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(length = 2000)
    private String description;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal price;

    /** Immutable business key shared with inventory, cart and order. */
    @Column(nullable = false, unique = true, length = 64, updatable = false)
    private String skuCode;
}
