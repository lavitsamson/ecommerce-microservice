package com.ecommerce.inventoryservice.model;

import jakarta.persistence.*;
import lombok.*;

/** Stock for one SKU. This table is the single source of truth for quantities. */
@Entity
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class Inventory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64)
    private String skuCode;

    @Column(nullable = false)
    private int quantity;
}
