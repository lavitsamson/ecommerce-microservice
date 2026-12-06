package com.ecommerce.paymentservice.event;

/** From order-service on {@code order-events}: refund the order's payment, if any. Other fields are ignored. */
public record OrderCancelledEvent(String orderNumber) {
}
