package com.ecommerce.orderservice.event;

import java.math.BigDecimal;

/**
 * Sent on {@code payment-requests} once the stock of an order is reserved: payment-service charges
 * {@code amount} and replies on {@code payment-results}.
 */
public record PaymentRequestedEvent(String orderNumber, String userId, BigDecimal amount) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "paymentRequested";
}
