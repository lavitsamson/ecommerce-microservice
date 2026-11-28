package com.ecommerce.cartservice.dto;

import com.ecommerce.cartservice.model.Cart;

import java.util.List;

public record CartResponse(String userId, List<Item> items) {

    public record Item(String skuCode, int quantity) {
    }

    public static CartResponse empty(String userId) {
        return new CartResponse(userId, List.of());
    }

    public static CartResponse from(Cart cart) {
        return new CartResponse(cart.getUserId(),
                cart.getItems().stream().map(i -> new Item(i.getSkuCode(), i.getQuantity())).toList());
    }
}
