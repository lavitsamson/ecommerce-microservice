package com.ecommerce.orderservice.event;

import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderStatus;

import java.math.BigDecimal;
import java.util.List;

/**
 * Sent on {@code order-status} when an order reaches CONFIRMED or CANCELLED, whatever the cause;
 * notification-service emails the customer. {@code email} is null for orders placed before the
 * address was stored.
 */
public record OrderStatusChangedEvent(String orderNumber, String userId, String email, OrderStatus status,
                                      String reason, BigDecimal totalAmount, List<Line> items) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "orderStatusChanged";

    public record Line(String skuCode, int quantity, BigDecimal price) {
    }

    public static OrderStatusChangedEvent of(Order order) {
        return new OrderStatusChangedEvent(order.getOrderNumber(), order.getUserId(), order.getUserEmail(),
                order.getStatus(), order.getStatusReason(), order.getTotalAmount(),
                order.getOrderLineItemsList().stream()
                        .map(l -> new Line(l.getSkuCode(), l.getQuantity(), l.getPrice()))
                        .toList());
    }
}
