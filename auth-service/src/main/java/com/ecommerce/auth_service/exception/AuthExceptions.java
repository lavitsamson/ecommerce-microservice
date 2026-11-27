package com.ecommerce.auth_service.exception;

/**
 * Domain exceptions for auth-service, mapped to HTTP responses by {@link GlobalExceptionHandler}.
 */
public final class AuthExceptions {

    private AuthExceptions() {
    }

    public static class EmailAlreadyUsedException extends RuntimeException {
        public EmailAlreadyUsedException() {
            super("Email is already registered");
        }
    }

    public static class InvalidCredentialsException extends RuntimeException {
        public InvalidCredentialsException() {
            super("Invalid credentials");
        }
    }

    public static class TooManyLoginAttemptsException extends RuntimeException {
        public TooManyLoginAttemptsException() {
            super("Too many failed login attempts. Try again later.");
        }
    }
}
