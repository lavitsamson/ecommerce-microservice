package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.InventoryServiceClient;
import com.ecommerce.orderservice.dto.InventoryResponse;
import com.ecommerce.orderservice.dto.OrderRequest;
import com.ecommerce.orderservice.dto.OrderLineItemsDto;
import com.ecommerce.orderservice.event.OrderPlacedEvent;
import com.ecommerce.orderservice.event.StockDeductEvent;
import com.ecommerce.orderservice.kafka.OrderProducer;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderLineItems;
import com.ecommerce.orderservice.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final OrderProducer orderProducer;

    public String placeOrder(OrderRequest orderRequest) {
        List<OrderLineItemsDto> orderedItems = orderRequest.getOrderLineItemsDtoList();
        if (orderedItems == null || orderedItems.isEmpty()) {
            throw new IllegalArgumentException("Order must contain at least one item.");
        }

        // Check stock for all items in a single call to inventory-service
        List<String> skuCodes = orderedItems.stream().map(OrderLineItemsDto::getSkuCode).toList();
        List<InventoryResponse> stock = inventoryServiceClient.isInStock(skuCodes);
        boolean allProductsInStock = stock.size() == skuCodes.stream().distinct().count()
                && stock.stream().allMatch(InventoryResponse::inStock);

        if (!allProductsInStock) {
            throw new IllegalArgumentException("One or more products are not in stock. Please try again later.");
        }

        // Proceed with saving the order
        Order order = Order.builder()
                .orderNumber(UUID.randomUUID().toString())
                .orderDate(LocalDateTime.now())
                .orderLineItemsList(orderedItems
                        .stream()
                        .map(this::mapToEntity)
                        .toList())
                .build();

        orderRepository.save(order);

        // Send Kafka Event
        orderProducer.sendMessage(new OrderPlacedEvent(order.getOrderNumber()));

        for (OrderLineItemsDto item : orderedItems) {
            StockDeductEvent event = new StockDeductEvent(item.getSkuCode(), item.getQuantity());
            orderProducer.sendStockDeductEvent(event);
        }

        return "Order placed successfully!";
    }

    private OrderLineItems mapToEntity(OrderLineItemsDto dto) {
        return OrderLineItems.builder()
                .price(dto.getPrice())
                .quantity(dto.getQuantity())
                .skuCode(dto.getSkuCode())
                .build();
    }
}
