package com.ecommerce.orderservice.event;

/** From inventory-service on {@code stock-reservation-result}: the order must be cancelled. */
public record StockRejectedEvent(String orderNumber, String reason) {
}
