package com.ecommerce.orderservice.event;

/** From inventory-service on {@code stock-reservation-result}: the order can be confirmed. */
public record StockReservedEvent(String orderNumber) {
}
