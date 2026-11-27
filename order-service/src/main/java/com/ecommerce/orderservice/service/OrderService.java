package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.InventoryServiceClient;
import com.ecommerce.orderservice.client.ProductServiceClient;
import com.ecommerce.orderservice.dto.InventoryResponse;
import com.ecommerce.orderservice.dto.OrderLineItemsDto;
import com.ecommerce.orderservice.dto.OrderRequest;
import com.ecommerce.orderservice.dto.OrderResponse;
import com.ecommerce.orderservice.dto.ProductPriceResponse;
import com.ecommerce.orderservice.event.OrderPlacedEvent;
import com.ecommerce.orderservice.event.StockDeductEvent;
import com.ecommerce.orderservice.kafka.OrderProducer;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderLineItems;
import com.ecommerce.orderservice.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class OrderService {

    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final ProductServiceClient productServiceClient;
    private final OrderProducer orderProducer;

    @Transactional
    public OrderResponse placeOrder(String userId, OrderRequest orderRequest) {
        List<OrderLineItemsDto> orderedItems = orderRequest.getOrderLineItemsDtoList();
        if (orderedItems == null || orderedItems.isEmpty()) {
            throw new IllegalArgumentException("Order must contain at least one item.");
        }
        List<String> skuCodes = orderedItems.stream().map(OrderLineItemsDto::getSkuCode).distinct().toList();

        // Prices are taken from product-service, never from the client.
        Map<String, BigDecimal> prices = productServiceClient.getPrices(skuCodes).stream()
                .filter(p -> p.price() != null)
                .collect(Collectors.toMap(ProductPriceResponse::skuCode,
                        p -> BigDecimal.valueOf(p.price()), (a, b) -> a));
        if (!prices.keySet().containsAll(skuCodes)) {
            throw new IllegalArgumentException("One or more products do not exist.");
        }

        // Check stock for all items in a single call to inventory-service
        List<InventoryResponse> stock = inventoryServiceClient.isInStock(skuCodes);
        boolean allProductsInStock = stock.size() == skuCodes.size()
                && stock.stream().allMatch(InventoryResponse::inStock);
        if (!allProductsInStock) {
            throw new IllegalArgumentException("One or more products are not in stock. Please try again later.");
        }

        List<OrderLineItems> lines = orderedItems.stream()
                .map(dto -> OrderLineItems.builder()
                        .skuCode(dto.getSkuCode())
                        .quantity(dto.getQuantity())
                        .price(prices.get(dto.getSkuCode()))
                        .build())
                .toList();
        BigDecimal total = lines.stream()
                .map(l -> l.getPrice().multiply(BigDecimal.valueOf(l.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Order order = orderRepository.save(Order.builder()
                .orderNumber(UUID.randomUUID().toString())
                .userId(userId)
                .orderDate(LocalDateTime.now())
                .totalAmount(total)
                .orderLineItemsList(lines)
                .build());

        // Send Kafka events
        orderProducer.sendMessage(new OrderPlacedEvent(order.getOrderNumber()));
        for (OrderLineItemsDto item : orderedItems) {
            orderProducer.sendStockDeductEvent(new StockDeductEvent(item.getSkuCode(), item.getQuantity()));
        }

        return OrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getOrders(String userId) {
        return orderRepository.findByUserIdOrderByOrderDateDesc(userId).stream()
                .map(OrderResponse::from)
                .toList();
    }
}
