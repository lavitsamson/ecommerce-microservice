package com.ecommerce.notificationservice.event;

import java.math.BigDecimal;
import java.util.List;

/**
 * From order-service on {@code order-status}: an order reached CONFIRMED or CANCELLED. {@code email}
 * is null for orders placed before order-service stored the address.
 */
public record OrderStatusChangedEvent(String orderNumber, String userId, String email, String status,
                                      String reason, BigDecimal totalAmount, List<Line> items) {

    public record Line(String skuCode, int quantity, BigDecimal price) {
    }
}
