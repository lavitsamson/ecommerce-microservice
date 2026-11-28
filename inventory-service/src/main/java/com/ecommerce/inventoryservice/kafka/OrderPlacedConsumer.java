package com.ecommerce.inventoryservice.kafka;

import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.service.InventoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Saga step: reserve stock for a new order; the outcome is sent back by {@link ReservationResultPublisher}. */
@Component
@RequiredArgsConstructor
@Slf4j
public class OrderPlacedConsumer {

    private final InventoryService inventoryService;

    @KafkaListener(topics = KafkaTopics.ORDER_PLACED, groupId = "inventory-group")
    public void onOrderPlaced(OrderPlacedEvent event) {
        log.info("Received order {}", event.orderNumber());
        inventoryService.reserve(event);
    }
}
