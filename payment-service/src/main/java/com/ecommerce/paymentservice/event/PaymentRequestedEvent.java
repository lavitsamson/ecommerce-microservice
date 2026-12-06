package com.ecommerce.paymentservice.event;

import java.math.BigDecimal;

/** From order-service on {@code payment-requests}, once the order's stock is reserved. */
public record PaymentRequestedEvent(String orderNumber, String userId, BigDecimal amount) {
}
