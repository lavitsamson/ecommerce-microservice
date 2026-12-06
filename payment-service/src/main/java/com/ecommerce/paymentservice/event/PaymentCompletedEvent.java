package com.ecommerce.paymentservice.event;

/** Reply on {@code payment-results}: the payment was captured. */
public record PaymentCompletedEvent(String orderNumber) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "paymentCompleted";
}
