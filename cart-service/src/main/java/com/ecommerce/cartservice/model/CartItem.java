package com.ecommerce.cartservice.model;

import jakarta.persistence.*;
import lombok.*;

/** One line per SKU per cart (enforced by the unique constraint); adding the same SKU again increases the quantity. */
@Entity
@Table(uniqueConstraints = @UniqueConstraint(columnNames = {"cart_id", "sku_code"}))
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class CartItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "sku_code", nullable = false, length = 64)
    private String skuCode;

    @Column(nullable = false)
    private Integer quantity;

    @ManyToOne(optional = false)
    @JoinColumn(name = "cart_id")
    private Cart cart;
}
