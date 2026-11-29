package com.ecommerce.orderservice.exception;

/**
 * Another service failed, timed out or its circuit is open. Mapped to 503 by
 * {@link GlobalExceptionHandler}.
 */
public class ServiceUnavailableException extends RuntimeException {
    public ServiceUnavailableException(String service, Throwable cause) {
        super(service + " is unavailable", cause);
    }
}
