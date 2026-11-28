package com.ecommerce.inventoryservice.event;

import java.util.List;

/** From order-service on {@code orderPlacedTopic}: reserve stock for all lines, or none. */
public record OrderPlacedEvent(String orderNumber, List<Item> items) {

    public record Item(String skuCode, Integer quantity) {
    }
}
