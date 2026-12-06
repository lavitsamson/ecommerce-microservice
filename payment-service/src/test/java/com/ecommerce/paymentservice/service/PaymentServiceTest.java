package com.ecommerce.paymentservice.service;

import com.ecommerce.paymentservice.event.PaymentCompletedEvent;
import com.ecommerce.paymentservice.event.PaymentFailedEvent;
import com.ecommerce.paymentservice.event.PaymentRequestedEvent;
import com.ecommerce.paymentservice.exception.NotFoundException;
import com.ecommerce.paymentservice.gateway.PaymentGateway;
import com.ecommerce.paymentservice.gateway.SimulatedPaymentGateway;
import com.ecommerce.paymentservice.model.Payment;
import com.ecommerce.paymentservice.outbox.Outbox;
import com.ecommerce.paymentservice.repository.PaymentRepository;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PaymentServiceTest {

    private static final BigDecimal AMOUNT = new BigDecimal("25.00");

    @Mock
    private PaymentRepository repository;
    @Mock
    private PaymentGateway gateway;
    @Mock
    private Outbox outbox;
    @Spy
    private SimpleMeterRegistry meters = new SimpleMeterRegistry();
    @InjectMocks
    private PaymentService service;

    private static Payment stored(Payment.Status status) {
        return Payment.builder().orderNumber("o-1").userId("42").amount(AMOUNT).status(status)
                .providerReference(status == Payment.Status.CAPTURED ? "SIM-1" : null)
                .reason(status == Payment.Status.DECLINED ? "Payment declined" : null)
                .createdAt(Instant.EPOCH).updatedAt(Instant.EPOCH).build();
    }

    private Payment saved() {
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Nested
    class Charge {

        @Test
        void anApprovedChargeIsCapturedAndReported() {
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.empty());
            when(gateway.charge("o-1", AMOUNT)).thenReturn(PaymentGateway.ChargeResult.approved("SIM-1"));

            service.charge(new PaymentRequestedEvent("o-1", "42", AMOUNT));

            Payment payment = saved();
            assertThat(payment.getStatus()).isEqualTo(Payment.Status.CAPTURED);
            assertThat(payment.getUserId()).isEqualTo("42");
            assertThat(payment.getAmount()).isEqualByComparingTo(AMOUNT);
            assertThat(payment.getProviderReference()).isEqualTo("SIM-1");
            verify(outbox).add("payment-results", "o-1", "paymentCompleted", new PaymentCompletedEvent("o-1"));
            assertThat(meters.get("payments").tag("result", "captured").counter().count()).isEqualTo(1);
        }

        @Test
        void aDeclinedChargeIsStoredAndReportedWithTheReason() {
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.empty());
            when(gateway.charge("o-1", AMOUNT)).thenReturn(PaymentGateway.ChargeResult.declined("Payment declined"));

            service.charge(new PaymentRequestedEvent("o-1", "42", AMOUNT));

            assertThat(saved().getStatus()).isEqualTo(Payment.Status.DECLINED);
            verify(outbox).add("payment-results", "o-1", "paymentFailed", new PaymentFailedEvent("o-1", "Payment declined"));
            assertThat(meters.get("payments").tag("result", "declined").counter().count()).isEqualTo(1);
        }

        @Test
        void anInvalidAmountIsDeclinedWithoutAskingTheProvider() {
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.empty());

            service.charge(new PaymentRequestedEvent("o-1", "42", BigDecimal.ZERO));

            assertThat(saved().getStatus()).isEqualTo(Payment.Status.DECLINED);
            verifyNoInteractions(gateway);
            verify(outbox).add("payment-results", "o-1", "paymentFailed", new PaymentFailedEvent("o-1", "Invalid amount"));
        }

        @Test
        void aRedeliveredRequestIsNotChargedAgainButAnsweredAgain() {
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.of(stored(Payment.Status.CAPTURED)));

            service.charge(new PaymentRequestedEvent("o-1", "42", AMOUNT));

            verifyNoInteractions(gateway);
            verify(repository, never()).save(any());
            verify(outbox).add("payment-results", "o-1", "paymentCompleted", new PaymentCompletedEvent("o-1"));
        }

        @Test
        void aRequestForAnOrderCancelledMeanwhileIsRefused() {
            Payment cancelled = stored(Payment.Status.CANCELLED);
            cancelled.setReason("Order cancelled");
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.of(cancelled));

            service.charge(new PaymentRequestedEvent("o-1", "42", AMOUNT));

            verifyNoInteractions(gateway);
            verify(outbox).add("payment-results", "o-1", "paymentFailed", new PaymentFailedEvent("o-1", "Order cancelled"));
        }
    }

    @Nested
    class Cancellation {

        @Test
        void aCapturedPaymentIsRefundedOnce() {
            Payment payment = stored(Payment.Status.CAPTURED);
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.of(payment));

            service.orderCancelled("o-1");
            service.orderCancelled("o-1"); // redelivered

            verify(gateway).refund("SIM-1", AMOUNT);
            assertThat(payment.getStatus()).isEqualTo(Payment.Status.REFUNDED);
            assertThat(payment.getUpdatedAt()).isAfter(Instant.EPOCH);
            assertThat(meters.get("payments").tag("result", "refunded").counter().count()).isEqualTo(1);
            verifyNoInteractions(outbox);
        }

        @Test
        void aDeclinedPaymentHasNothingToRefund() {
            Payment payment = stored(Payment.Status.DECLINED);
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.of(payment));

            service.orderCancelled("o-1");

            verifyNoInteractions(gateway);
            assertThat(payment.getStatus()).isEqualTo(Payment.Status.DECLINED);
        }

        @Test
        void aCancellationBeforeAnyRequestLeavesARecordThatRefusesTheRequest() {
            when(repository.lockByOrderNumber("o-1")).thenReturn(Optional.empty());

            service.orderCancelled("o-1");

            Payment record = saved();
            assertThat(record.getStatus()).isEqualTo(Payment.Status.CANCELLED);
            assertThat(record.getUserId()).isNull();
            verifyNoInteractions(gateway);
        }
    }

    @Nested
    class Reads {

        @Test
        void theCustomerSeesTheirPayment() {
            when(repository.findByOrderNumberAndUserId("o-1", "42")).thenReturn(Optional.of(stored(Payment.Status.CAPTURED)));

            assertThat(service.getPayment("42", "o-1").status()).isEqualTo(Payment.Status.CAPTURED);
        }

        @Test
        void someoneElsesPaymentIsNotFound() {
            when(repository.findByOrderNumberAndUserId("o-1", "7")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getPayment("7", "o-1")).isInstanceOf(NotFoundException.class);
        }
    }

    @Nested
    class Simulator {

        private final SimulatedPaymentGateway simulator = new SimulatedPaymentGateway(new BigDecimal("100.00"));

        @Test
        void approvesUpToTheLimit() {
            PaymentGateway.ChargeResult result = simulator.charge("o-1", new BigDecimal("100.00"));
            assertThat(result.approved()).isTrue();
            assertThat(result.reference()).startsWith("SIM-");
        }

        @Test
        void declinesAboveTheLimit() {
            PaymentGateway.ChargeResult result = simulator.charge("o-1", new BigDecimal("100.01"));
            assertThat(result.approved()).isFalse();
            assertThat(result.declineReason()).isEqualTo("Payment declined");
        }
    }
}
