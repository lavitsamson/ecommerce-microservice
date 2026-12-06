package com.ecommerce.paymentservice.kafka;

import com.ecommerce.paymentservice.config.KafkaTopics;
import com.ecommerce.paymentservice.event.PaymentRequestedEvent;
import com.ecommerce.paymentservice.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Saga step: charge the order's total; the outcome goes back to order-service. */
@Component
@RequiredArgsConstructor
public class PaymentRequestsConsumer {

    private final PaymentService paymentService;

    @KafkaListener(topics = KafkaTopics.PAYMENT_REQUESTS, groupId = "payment-group")
    public void onRequested(PaymentRequestedEvent event) {
        paymentService.charge(event);
    }
}
