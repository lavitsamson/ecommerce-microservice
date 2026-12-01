package com.ecommerce.cartservice.event;

/**
 * From order-service on {@code order-events}. Mapped only so that it can be read and ignored: a
 * cancelled order does not put items back into the cart.
 */
public record OrderCancelledEvent(String orderNumber) {
}
