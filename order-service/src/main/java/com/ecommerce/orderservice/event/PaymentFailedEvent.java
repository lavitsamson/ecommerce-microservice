package com.ecommerce.orderservice.event;

/** From payment-service on {@code payment-results}: nothing was charged, the order must be cancelled. */
public record PaymentFailedEvent(String orderNumber, String reason) {
}
