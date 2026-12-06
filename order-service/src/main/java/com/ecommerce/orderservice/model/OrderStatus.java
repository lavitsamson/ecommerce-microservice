package com.ecommerce.orderservice.model;

/**
 * Order lifecycle (saga):
 * PENDING when placed -> AWAITING_PAYMENT once inventory reserved the stock -> CONFIRMED once
 * payment-service captured the payment. CANCELLED if the stock could not be reserved or the payment
 * was declined (the reserved stock is then put back).
 * The customer can also cancel an order that is not cancelled yet (stock put back, payment refunded).
 */
public enum OrderStatus {
    PENDING,
    AWAITING_PAYMENT,
    CONFIRMED,
    CANCELLED
}
