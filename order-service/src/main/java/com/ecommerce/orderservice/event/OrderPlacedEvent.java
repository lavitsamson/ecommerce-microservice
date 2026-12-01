package com.ecommerce.orderservice.event;

import java.util.List;

/** Sent on {@code order-events}; inventory-service reserves stock for all lines (or none) and replies. */
public record OrderPlacedEvent(String orderNumber, List<Item> items) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "orderPlaced";

    public record Item(String skuCode, int quantity) {
    }
}
