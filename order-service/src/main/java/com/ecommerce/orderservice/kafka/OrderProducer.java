package com.ecommerce.orderservice.kafka;

import com.ecommerce.orderservice.event.OrderPlacedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Sends the order-placed event only after the order row has committed, so inventory never
 * reserves stock for an order that does not exist.
 * <p>
 * Limitation: if Kafka is unreachable right after the commit, the event is lost and the order
 * stays PENDING (no transactional outbox yet).
 */
@Component
@RequiredArgsConstructor
public class OrderProducer {

    public static final String ORDER_PLACED_TOPIC = "orderPlacedTopic";
    public static final String STOCK_RESERVATION_RESULT_TOPIC = "stock-reservation-result";

    // Single template from Spring Boot auto-configuration (serializers set in application.yml).
    private final KafkaTemplate<String, Object> kafkaTemplate;

    @TransactionalEventListener
    public void on(OrderPlacedEvent event) {
        kafkaTemplate.send(ORDER_PLACED_TOPIC, event.orderNumber(), event);
    }
}
