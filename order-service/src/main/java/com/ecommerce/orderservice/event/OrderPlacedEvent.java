package com.ecommerce.orderservice.event;

import java.util.List;

/**
 * Sent on {@code order-events}; inventory-service reserves stock for all lines (or none) and replies.
 * For an order placed from the cart ({@code fromCart}), cart-service removes the ordered quantities
 * from {@code userId}'s cart.
 */
public record OrderPlacedEvent(String orderNumber, List<Item> items, String userId, boolean fromCart) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "orderPlaced";

    public record Item(String skuCode, int quantity) {
    }
}
