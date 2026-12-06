package com.ecommerce.orderservice.kafka;

import com.ecommerce.orderservice.config.KafkaTopicConfig;
import com.ecommerce.orderservice.event.PaymentCompletedEvent;
import com.ecommerce.orderservice.event.PaymentFailedEvent;
import com.ecommerce.orderservice.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Final saga step: payment-service's reply confirms the order, or cancels it (stock put back). */
@Component
@RequiredArgsConstructor
@KafkaListener(topics = KafkaTopicConfig.PAYMENT_RESULTS_TOPIC, groupId = "order-group")
public class PaymentResultConsumer {

    private final OrderService orderService;

    @KafkaHandler
    public void onCompleted(PaymentCompletedEvent event) {
        orderService.paymentCompleted(event.orderNumber());
    }

    @KafkaHandler
    public void onFailed(PaymentFailedEvent event) {
        orderService.paymentFailed(event.orderNumber(), event.reason());
    }
}
