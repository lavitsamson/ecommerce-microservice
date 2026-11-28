package com.ecommerce.inventoryservice.event;

/** From product-service on {@code product-events}: the SKU no longer exists. */
public record ProductDeletedEvent(String skuCode) {
}
