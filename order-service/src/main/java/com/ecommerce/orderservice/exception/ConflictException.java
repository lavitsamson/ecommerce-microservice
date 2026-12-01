package com.ecommerce.orderservice.exception;

/** The request is valid but not in the resource's current state; mapped to 409 by {@link GlobalExceptionHandler}. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
