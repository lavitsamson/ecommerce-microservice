package com.ecommerce.orderservice.event;

/** From payment-service on {@code payment-results}: the payment was captured, the order can be confirmed. */
public record PaymentCompletedEvent(String orderNumber) {
}
