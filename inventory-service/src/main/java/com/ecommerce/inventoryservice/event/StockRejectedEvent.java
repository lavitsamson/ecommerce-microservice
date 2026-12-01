package com.ecommerce.inventoryservice.event;

/** Reply to order-service on {@code stock-reservation-result}: nothing was deducted. */
public record StockRejectedEvent(String orderNumber, String reason) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "stockRejected";
}
