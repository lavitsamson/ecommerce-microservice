package com.ecommerce.orderservice.model;

import jakarta.persistence.*;
import lombok.*;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

@Entity
@Table(name = "t_orders")
@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class Order {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, unique = true, length = 64, updatable = false)
    private String orderNumber;

    /** Id of the user who placed the order (from the verified JWT, via the gateway). */
    @Column(nullable = false, length = 64, updatable = false)
    private String userId;

    /**
     * The customer's email address when the order was placed (the token's email claim), for
     * notification-service. Null for orders placed before it was stored.
     */
    @Column(updatable = false)
    private String userEmail;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private OrderStatus status;

    /** Why the order was cancelled; null otherwise. */
    private String statusReason;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal totalAmount;

    @OneToMany(cascade = CascadeType.ALL)
    private List<OrderLineItems> orderLineItemsList;

    @Column(nullable = false)
    private LocalDateTime orderDate;
}
