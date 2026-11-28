package com.ecommerce.inventoryservice.dto;

/** {@code inStock} is kept for convenience; callers that need a given amount should compare {@code quantity}. */
public record InventoryResponse(String skuCode, boolean inStock, int quantity) {

    public static InventoryResponse of(String skuCode, int quantity) {
        return new InventoryResponse(skuCode, quantity > 0, quantity);
    }
}
