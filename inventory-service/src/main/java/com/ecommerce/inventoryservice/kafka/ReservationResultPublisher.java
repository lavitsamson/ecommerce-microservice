package com.ecommerce.inventoryservice.kafka;

import com.ecommerce.inventoryservice.event.StockRejectedEvent;
import com.ecommerce.inventoryservice.event.StockReservedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Replies to order-service only after the reservation (stock deduction + reservation record) has committed.
 * Messages are keyed by order number so all results for one order stay in order.
 */
@Component
@RequiredArgsConstructor
public class ReservationResultPublisher {

    private final KafkaTemplate<String, Object> kafkaTemplate;

    @TransactionalEventListener
    public void on(StockReservedEvent event) {
        kafkaTemplate.send(KafkaTopics.STOCK_RESERVATION_RESULT, event.orderNumber(), event);
    }

    @TransactionalEventListener
    public void on(StockRejectedEvent event) {
        kafkaTemplate.send(KafkaTopics.STOCK_RESERVATION_RESULT, event.orderNumber(), event);
    }
}
