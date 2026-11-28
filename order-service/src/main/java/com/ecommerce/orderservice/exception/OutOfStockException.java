package com.ecommerce.orderservice.exception;

/** Not enough stock for at least one line at the time of ordering. Mapped to 409. */
public class OutOfStockException extends RuntimeException {
    public OutOfStockException(String message) {
        super(message);
    }
}
