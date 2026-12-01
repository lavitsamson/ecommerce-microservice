package com.ecommerce.orderservice.dto;

import java.util.List;

/** The user's cart as cart-service returns it ({@code GET /api/cart}). */
public record CartResponse(String userId, List<Item> items) {

    public record Item(String skuCode, int quantity) {
    }
}
