package com.ecommerce.paymentservice.gateway;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Stands in for a real payment provider. Deterministic, so tests and demos can choose the outcome:
 * it approves every amount up to {@code payment.simulator.decline-above} (PAYMENT_DECLINE_ABOVE,
 * default 10000.00) and declines anything larger.
 */
@Component
@Slf4j
public class SimulatedPaymentGateway implements PaymentGateway {

    public static final String DECLINED = "Payment declined";

    private final BigDecimal declineAbove;

    public SimulatedPaymentGateway(@Value("${payment.simulator.decline-above:10000.00}") BigDecimal declineAbove) {
        this.declineAbove = declineAbove;
    }

    @Override
    public ChargeResult charge(String orderNumber, BigDecimal amount) {
        if (amount.compareTo(declineAbove) > 0) {
            log.info("Simulated provider declines {} for order {} (limit {})", amount, orderNumber, declineAbove);
            return ChargeResult.declined(DECLINED);
        }
        return ChargeResult.approved("SIM-" + UUID.randomUUID());
    }

    @Override
    public void refund(String providerReference, BigDecimal amount) {
        log.info("Simulated provider refunds {} of charge {}", amount, providerReference);
    }
}
