package com.ecommerce.orderservice.event;

import java.util.List;

/**
 * Sent on {@code order-events} when the customer cancels an order; inventory-service puts back the
 * stock it reserved for it, if any. Same topic and key as {@link OrderPlacedEvent}, so inventory
 * always sees the cancellation after the order it cancels.
 */
public record OrderCancelledEvent(String orderNumber, List<OrderPlacedEvent.Item> items) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "orderCancelled";
}
