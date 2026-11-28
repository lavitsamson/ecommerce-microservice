package com.ecommerce.orderservice.event;

import java.util.List;

/** Sent on {@code orderPlacedTopic}; inventory-service reserves stock for all lines (or none) and replies. */
public record OrderPlacedEvent(String orderNumber, List<Item> items) {

    public record Item(String skuCode, int quantity) {
    }
}
