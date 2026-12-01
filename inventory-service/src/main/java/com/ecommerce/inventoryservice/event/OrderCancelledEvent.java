package com.ecommerce.inventoryservice.event;

import java.util.List;

/**
 * From order-service on {@code order-events}: the customer cancelled the order. The lines are the
 * order's, which are exactly the ones its reservation deducted.
 */
public record OrderCancelledEvent(String orderNumber, List<OrderPlacedEvent.Item> items) {
}
