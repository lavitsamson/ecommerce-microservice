package com.ecommerce.productservice.exception;

/** Mapped to 409 by {@link GlobalExceptionHandler}. */
public class ConflictException extends RuntimeException {
    public ConflictException(String message) {
        super(message);
    }
}
