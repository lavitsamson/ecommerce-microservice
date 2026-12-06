package com.ecommerce.paymentservice.gateway;

import java.math.BigDecimal;

/** The payment provider. Only a simulated one exists ({@link SimulatedPaymentGateway}). */
public interface PaymentGateway {

    /**
     * Charges the customer for an order. A real provider would get {@code orderNumber} as its
     * idempotency key, so a retried call never charges twice.
     */
    ChargeResult charge(String orderNumber, BigDecimal amount);

    /** Pays back a captured charge in full. */
    void refund(String providerReference, BigDecimal amount);

    /** {@code reference} is set when approved, {@code declineReason} when not. */
    record ChargeResult(boolean approved, String reference, String declineReason) {

        public static ChargeResult approved(String reference) {
            return new ChargeResult(true, reference, null);
        }

        public static ChargeResult declined(String reason) {
            return new ChargeResult(false, null, reason);
        }
    }
}
