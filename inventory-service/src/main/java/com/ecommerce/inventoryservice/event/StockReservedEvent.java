package com.ecommerce.inventoryservice.event;

/** Reply to order-service on {@code stock-reservation-result}: stock was deducted for every line. */
public record StockReservedEvent(String orderNumber) {
}
