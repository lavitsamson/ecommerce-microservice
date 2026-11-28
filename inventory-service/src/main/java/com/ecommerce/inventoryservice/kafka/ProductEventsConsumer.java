package com.ecommerce.inventoryservice.kafka;

import com.ecommerce.inventoryservice.event.ProductCreatedEvent;
import com.ecommerce.inventoryservice.event.ProductDeletedEvent;
import com.ecommerce.inventoryservice.service.InventoryService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Keeps one inventory row per catalogue SKU. Both handlers are idempotent (safe on redelivery). */
@Component
@RequiredArgsConstructor
@Slf4j
@KafkaListener(topics = KafkaTopics.PRODUCT_EVENTS, groupId = "inventory-group")
public class ProductEventsConsumer {

    private final InventoryService inventoryService;

    @KafkaHandler
    public void onCreated(ProductCreatedEvent event) {
        log.info("Received {}", event);
        inventoryService.createIfAbsent(event.skuCode(), event.quantity() != null ? event.quantity() : 0);
    }

    @KafkaHandler
    public void onDeleted(ProductDeletedEvent event) {
        log.info("Received {}", event);
        inventoryService.delete(event.skuCode());
    }
}
