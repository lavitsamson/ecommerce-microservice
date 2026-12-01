package com.ecommerce.inventoryservice.kafka;

import com.ecommerce.inventoryservice.event.OrderCancelledEvent;
import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.service.InventoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Saga steps: reserve stock for a new order (the outcome goes back to order-service), and put it
 * back when the customer cancels the order. Both come on one topic keyed by order number, so the
 * cancellation of an order is always handled after its placement.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@KafkaListener(topics = KafkaTopics.ORDER_EVENTS, groupId = "inventory-group")
public class OrderEventsConsumer {

    private final InventoryService inventoryService;

    @KafkaHandler
    public void onPlaced(OrderPlacedEvent event) {
        log.info("Received order {}", event.orderNumber());
        inventoryService.reserve(event);
    }

    @KafkaHandler
    public void onCancelled(OrderCancelledEvent event) {
        log.info("Received cancellation of order {}", event.orderNumber());
        inventoryService.release(event);
    }
}
