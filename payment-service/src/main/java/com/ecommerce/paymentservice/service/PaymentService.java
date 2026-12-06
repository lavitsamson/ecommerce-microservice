package com.ecommerce.paymentservice.service;

import com.ecommerce.paymentservice.config.KafkaTopics;
import com.ecommerce.paymentservice.dto.PaymentResponse;
import com.ecommerce.paymentservice.event.PaymentCompletedEvent;
import com.ecommerce.paymentservice.event.PaymentFailedEvent;
import com.ecommerce.paymentservice.event.PaymentRequestedEvent;
import com.ecommerce.paymentservice.exception.NotFoundException;
import com.ecommerce.paymentservice.gateway.PaymentGateway;
import com.ecommerce.paymentservice.model.Payment;
import com.ecommerce.paymentservice.outbox.Outbox;
import com.ecommerce.paymentservice.repository.PaymentRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * The payment step of the order saga.
 * <ul>
 *   <li>{@link #charge}: order-service asks for the payment once the stock is reserved. The outcome
 *       is stored per order number and the reply queued in the outbox, in one transaction.</li>
 *   <li>{@link #orderCancelled}: a captured payment is refunded.</li>
 * </ul>
 * A payment request (on payment-requests) and a cancellation (on order-events) travel on different
 * topics, so they can arrive in either order. Both lock the order's payment row, and a cancellation
 * that comes first leaves a CANCELLED record, so the late request is refused instead of charged. If
 * both find no row at the same moment, one insert fails on the unique order number and its message
 * is retried, and then finds the other's row.
 * <p>
 * Metric {@code payments{result=captured|declined|refunded}}.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PaymentService {

    static final String ORDER_CANCELLED = "Order cancelled";
    static final String INVALID_AMOUNT = "Invalid amount";

    private final PaymentRepository repository;
    private final PaymentGateway gateway;
    private final Outbox outbox;
    private final MeterRegistry meters;

    /**
     * Charges the order's total, once. A redelivered request is not charged again: the stored
     * outcome is sent again instead (the first reply may have been lost).
     */
    @Transactional
    public void charge(PaymentRequestedEvent request) {
        String orderNumber = request.orderNumber();
        Payment existing = repository.lockByOrderNumber(orderNumber).orElse(null);
        if (existing != null) {
            log.info("Payment for order {} already {}, re-sending the result", orderNumber, existing.getStatus());
            publishResult(existing);
            return;
        }

        BigDecimal amount = request.amount();
        Instant now = Instant.now();
        Payment payment = Payment.builder()
                .orderNumber(orderNumber)
                .userId(request.userId())
                .amount(amount)
                .createdAt(now)
                .updatedAt(now)
                .build();
        if (amount == null || amount.signum() <= 0) {
            payment.setStatus(Payment.Status.DECLINED);
            payment.setReason(INVALID_AMOUNT);
        } else {
            PaymentGateway.ChargeResult result = gateway.charge(orderNumber, amount);
            payment.setStatus(result.approved() ? Payment.Status.CAPTURED : Payment.Status.DECLINED);
            payment.setReason(result.declineReason());
            payment.setProviderReference(result.reference());
        }
        repository.save(payment);
        count(payment.getStatus() == Payment.Status.CAPTURED ? "captured" : "declined");
        log.info("Order {}: payment {} {}{}", orderNumber, amount, payment.getStatus(),
                payment.getReason() != null ? " (" + payment.getReason() + ")" : "");
        publishResult(payment);
    }

    /**
     * The order was cancelled: refund a captured payment, once.
     * <ul>
     *   <li>CAPTURED: refunded in full, now REFUNDED, so a redelivered cancellation changes nothing.</li>
     *   <li>DECLINED, REFUNDED or CANCELLED: nothing was charged, or it was already paid back.</li>
     *   <li>No payment yet: a CANCELLED record, so a payment request still on its way is refused.</li>
     * </ul>
     */
    @Transactional
    public void orderCancelled(String orderNumber) {
        Payment payment = repository.lockByOrderNumber(orderNumber).orElse(null);
        Instant now = Instant.now();
        if (payment == null) {
            repository.save(Payment.builder()
                    .orderNumber(orderNumber)
                    .status(Payment.Status.CANCELLED)
                    .reason(ORDER_CANCELLED)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
            log.info("Order {} cancelled before its payment was requested", orderNumber);
            return;
        }
        if (payment.getStatus() != Payment.Status.CAPTURED) {
            log.info("Order {} cancelled, payment {}: nothing to refund", orderNumber, payment.getStatus());
            return;
        }
        gateway.refund(payment.getProviderReference(), payment.getAmount());
        payment.setStatus(Payment.Status.REFUNDED);
        payment.setReason(ORDER_CANCELLED);
        payment.setUpdatedAt(now);
        count("refunded");
        log.info("Order {}: payment {} REFUNDED", orderNumber, payment.getAmount());
    }

    /** Only the customer who paid can see a payment; anyone else gets 404. */
    @Transactional(readOnly = true)
    public PaymentResponse getPayment(String userId, String orderNumber) {
        return repository.findByOrderNumberAndUserId(orderNumber, userId)
                .map(PaymentResponse::from)
                .orElseThrow(() -> new NotFoundException("Payment not found"));
    }

    /** A refunded payment was a successful one: a redelivered request gets the same reply. */
    private void publishResult(Payment payment) {
        String orderNumber = payment.getOrderNumber();
        if (payment.getStatus() == Payment.Status.CAPTURED || payment.getStatus() == Payment.Status.REFUNDED) {
            outbox.add(KafkaTopics.PAYMENT_RESULTS, orderNumber, PaymentCompletedEvent.TYPE,
                    new PaymentCompletedEvent(orderNumber));
        } else {
            outbox.add(KafkaTopics.PAYMENT_RESULTS, orderNumber, PaymentFailedEvent.TYPE,
                    new PaymentFailedEvent(orderNumber, payment.getReason()));
        }
    }

    private void count(String result) {
        meters.counter("payments", "result", result).increment();
    }
}
