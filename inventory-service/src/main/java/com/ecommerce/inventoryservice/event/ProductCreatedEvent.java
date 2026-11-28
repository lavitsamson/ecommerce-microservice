package com.ecommerce.inventoryservice.event;

/** From product-service on {@code product-events}: create the stock row with the initial quantity. */
public record ProductCreatedEvent(String skuCode, Integer quantity) {
}
