package com.ecommerce.paymentservice.kafka;

import com.ecommerce.paymentservice.config.KafkaTopics;
import com.ecommerce.paymentservice.event.OrderCancelledEvent;
import com.ecommerce.paymentservice.event.OrderPlacedEvent;
import com.ecommerce.paymentservice.service.PaymentService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** A cancelled order's payment is refunded; placed orders are not this service's business yet. */
@Component
@RequiredArgsConstructor
@KafkaListener(topics = KafkaTopics.ORDER_EVENTS, groupId = "payment-group")
public class OrderEventsConsumer {

    private final PaymentService paymentService;

    @KafkaHandler
    public void onPlaced(OrderPlacedEvent event) {
        // The payment is requested once the stock is reserved, on payment-requests.
    }

    @KafkaHandler
    public void onCancelled(OrderCancelledEvent event) {
        paymentService.orderCancelled(event.orderNumber());
    }
}
