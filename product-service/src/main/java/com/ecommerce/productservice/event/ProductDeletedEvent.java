package com.ecommerce.productservice.event;

/** Published on {@code product-events}; inventory-service removes the stock row. */
public record ProductDeletedEvent(String skuCode) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "productDeleted";
}
