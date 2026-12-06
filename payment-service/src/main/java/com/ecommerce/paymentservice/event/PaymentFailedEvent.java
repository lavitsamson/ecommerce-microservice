package com.ecommerce.paymentservice.event;

/** Reply on {@code payment-results}: nothing was charged; order-service cancels the order. */
public record PaymentFailedEvent(String orderNumber, String reason) {

    /** Logical type id in the {@code __TypeId__} header. */
    public static final String TYPE = "paymentFailed";
}
