package com.ecommerce.orderservice.exception;

/** The order request refers to something that does not exist (e.g. unknown SKU). Mapped to 400. */
public class InvalidOrderException extends RuntimeException {
    public InvalidOrderException(String message) {
        super(message);
    }
}
