package com.ecommerce.paymentservice.event;

/**
 * From order-service on {@code order-events}. Not acted on (the payment is requested only once the
 * stock is reserved), but it shares the topic with {@link OrderCancelledEvent}. Other fields are ignored.
 */
public record OrderPlacedEvent(String orderNumber) {
}
