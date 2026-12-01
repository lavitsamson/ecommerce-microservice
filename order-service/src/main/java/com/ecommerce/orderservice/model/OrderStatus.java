package com.ecommerce.orderservice.model;

/**
 * Order lifecycle (saga):
 * PENDING when placed -> CONFIRMED once inventory reserved the stock, or CANCELLED if it could not.
 * The customer can also cancel a PENDING or CONFIRMED order (CANCELLED, stock released).
 */
public enum OrderStatus {
    PENDING,
    CONFIRMED,
    CANCELLED
}
