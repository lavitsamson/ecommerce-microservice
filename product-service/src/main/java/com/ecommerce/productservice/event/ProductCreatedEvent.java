package com.ecommerce.productservice.event;

/** Published on {@code product-events}; inventory-service creates the stock row from it. */
public record ProductCreatedEvent(String skuCode, int quantity) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "productCreated";
}
