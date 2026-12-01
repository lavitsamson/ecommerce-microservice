package com.ecommerce.inventoryservice.kafka;

import com.ecommerce.inventoryservice.event.OrderCancelledEvent;
import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.event.ProductCreatedEvent;
import com.ecommerce.inventoryservice.event.ProductDeletedEvent;
import com.ecommerce.inventoryservice.service.InventoryService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class ConsumersTest {

    @Mock
    private InventoryService inventoryService;

    @Test
    void productCreatedCreatesTheStockRow() {
        new ProductEventsConsumer(inventoryService).onCreated(new ProductCreatedEvent("SKU-1", 5));
        verify(inventoryService).createIfAbsent("SKU-1", 5);
    }

    @Test
    void productCreatedWithoutQuantityStartsAtZero() {
        new ProductEventsConsumer(inventoryService).onCreated(new ProductCreatedEvent("SKU-1", null));
        verify(inventoryService).createIfAbsent("SKU-1", 0);
    }

    @Test
    void productDeletedRemovesTheStockRow() {
        new ProductEventsConsumer(inventoryService).onDeleted(new ProductDeletedEvent("SKU-1"));
        verify(inventoryService).delete("SKU-1");
    }

    @Test
    void orderPlacedIsReserved() {
        OrderPlacedEvent event = new OrderPlacedEvent("o-1", List.of(new OrderPlacedEvent.Item("SKU-1", 1)));
        new OrderEventsConsumer(inventoryService).onPlaced(event);
        verify(inventoryService).reserve(event);
    }

    @Test
    void orderCancelledIsReleased() {
        OrderCancelledEvent event = new OrderCancelledEvent("o-1", List.of(new OrderPlacedEvent.Item("SKU-1", 1)));
        new OrderEventsConsumer(inventoryService).onCancelled(event);
        verify(inventoryService).release(event);
    }
}
