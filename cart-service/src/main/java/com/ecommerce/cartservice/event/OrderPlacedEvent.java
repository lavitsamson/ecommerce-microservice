package com.ecommerce.cartservice.event;

import java.util.List;

/**
 * From order-service on {@code order-events}. Only an order placed from the cart ({@code fromCart})
 * concerns cart-service: its quantities are removed from {@code userId}'s cart.
 */
public record OrderPlacedEvent(String orderNumber, List<Item> items, String userId, boolean fromCart) {

    public record Item(String skuCode, Integer quantity) {
    }
}
