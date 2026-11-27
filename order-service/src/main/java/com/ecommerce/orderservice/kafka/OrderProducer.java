package com.ecommerce.orderservice.kafka;

import com.ecommerce.orderservice.event.OrderPlacedEvent;
import com.ecommerce.orderservice.event.StockDeductEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class OrderProducer {

    public static final String ORDER_PLACED_TOPIC = "orderPlacedTopic";
    public static final String STOCK_DEDUCT_TOPIC = "stock-deduct-topic";

    // Single template from Spring Boot auto-configuration (serializers set in application.yml).
    private final KafkaTemplate<String, Object> kafkaTemplate;

    public void sendMessage(OrderPlacedEvent event) {
        kafkaTemplate.send(ORDER_PLACED_TOPIC, event.getOrderNumber(), event);
    }

    public void sendStockDeductEvent(StockDeductEvent event) {
        // Keyed by SKU so all deductions for one SKU land on the same partition, in order.
        kafkaTemplate.send(STOCK_DEDUCT_TOPIC, event.getSkuCode(), event);
    }
}
