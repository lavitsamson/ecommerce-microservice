package com.ecommerce.cartservice.exception;

/** The requested change would break a cart rule (e.g. quantity limit). Mapped to 400. */
public class InvalidCartException extends RuntimeException {
    public InvalidCartException(String message) {
        super(message);
    }
}
