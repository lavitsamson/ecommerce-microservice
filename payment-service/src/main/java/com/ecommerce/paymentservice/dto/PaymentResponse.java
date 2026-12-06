package com.ecommerce.paymentservice.dto;

import com.ecommerce.paymentservice.model.Payment;

import java.math.BigDecimal;
import java.time.Instant;

public record PaymentResponse(String orderNumber,
                              BigDecimal amount,
                              Payment.Status status,
                              String reason,
                              Instant createdAt,
                              Instant updatedAt) {

    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(payment.getOrderNumber(), payment.getAmount(), payment.getStatus(),
                payment.getReason(), payment.getCreatedAt(), payment.getUpdatedAt());
    }
}
