package com.ecommerce.orderservice.model;

/**
 * Order lifecycle (saga):
 * PENDING when placed -> CONFIRMED once inventory reserved the stock, or CANCELLED if it could not.
 */
public enum OrderStatus {
    PENDING,
    CONFIRMED,
    CANCELLED
}
