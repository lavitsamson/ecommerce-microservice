package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.InventoryServiceClient;
import com.ecommerce.orderservice.client.ProductServiceClient;
import com.ecommerce.orderservice.dto.InventoryResponse;
import com.ecommerce.orderservice.dto.OrderLineItemsDto;
import com.ecommerce.orderservice.dto.OrderRequest;
import com.ecommerce.orderservice.dto.OrderResponse;
import com.ecommerce.orderservice.dto.ProductPriceResponse;
import com.ecommerce.orderservice.event.OrderPlacedEvent;
import com.ecommerce.orderservice.exception.InvalidOrderException;
import com.ecommerce.orderservice.exception.NotFoundException;
import com.ecommerce.orderservice.exception.OutOfStockException;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderLineItems;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.repository.OrderRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Orders follow a choreographed saga:
 * <ol>
 *   <li>{@link #placeOrder}: prices from product-service, a quick stock pre-check, then the order is
 *       stored as PENDING and an order-placed event is sent (after commit).</li>
 *   <li>inventory-service reserves the stock atomically and replies.</li>
 *   <li>{@link #confirm} / {@link #cancel} move the order to CONFIRMED or CANCELLED.</li>
 * </ol>
 * The pre-check only gives the client a fast, clear error; the reservation in inventory-service
 * is what actually guarantees stock is never oversold.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final ProductServiceClient productServiceClient;
    private final ApplicationEventPublisher events;

    @Transactional
    public OrderResponse placeOrder(String userId, OrderRequest orderRequest) {
        // One line per SKU: duplicate lines in the request are summed.
        Map<String, Integer> requested = new LinkedHashMap<>();
        for (OrderLineItemsDto dto : orderRequest.getOrderLineItemsDtoList()) {
            requested.merge(dto.getSkuCode().trim(), dto.getQuantity(), Integer::sum);
        }
        List<String> skuCodes = List.copyOf(requested.keySet());

        // Prices are taken from product-service, never from the client.
        Map<String, BigDecimal> prices = productServiceClient.getPrices(skuCodes).stream()
                .filter(p -> p.price() != null)
                .collect(Collectors.toMap(ProductPriceResponse::skuCode, ProductPriceResponse::price, (a, b) -> a));
        List<String> unknown = skuCodes.stream().filter(sku -> !prices.containsKey(sku)).toList();
        if (!unknown.isEmpty()) {
            throw new InvalidOrderException("Unknown products: " + String.join(", ", unknown));
        }

        // Fast pre-check, one call for all SKUs, comparing the requested quantity.
        Map<String, Integer> available = inventoryServiceClient.isInStock(skuCodes).stream()
                .collect(Collectors.toMap(InventoryResponse::skuCode, InventoryResponse::quantity, (a, b) -> a));
        List<String> insufficient = skuCodes.stream()
                .filter(sku -> available.getOrDefault(sku, 0) < requested.get(sku))
                .toList();
        if (!insufficient.isEmpty()) {
            throw new OutOfStockException("Insufficient stock for: " + String.join(", ", insufficient));
        }

        List<OrderLineItems> lines = requested.entrySet().stream()
                .map(e -> OrderLineItems.builder()
                        .skuCode(e.getKey())
                        .quantity(e.getValue())
                        .price(prices.get(e.getKey()))
                        .build())
                .toList();
        BigDecimal total = lines.stream()
                .map(l -> l.getPrice().multiply(BigDecimal.valueOf(l.getQuantity())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);

        Order order = orderRepository.save(Order.builder()
                .orderNumber(UUID.randomUUID().toString())
                .userId(userId)
                .status(OrderStatus.PENDING)
                .orderDate(LocalDateTime.now())
                .totalAmount(total)
                .orderLineItemsList(lines)
                .build());

        // Sent to Kafka by OrderProducer once this transaction has committed.
        events.publishEvent(new OrderPlacedEvent(order.getOrderNumber(),
                lines.stream().map(l -> new OrderPlacedEvent.Item(l.getSkuCode(), l.getQuantity())).toList()));

        return OrderResponse.from(order);
    }

    @Transactional(readOnly = true)
    public List<OrderResponse> getOrders(String userId) {
        return orderRepository.findByUserIdOrderByOrderDateDesc(userId).stream()
                .map(OrderResponse::from)
                .toList();
    }

    /** Only the owner can see an order; anyone else gets 404 (the order's existence is not revealed). */
    @Transactional(readOnly = true)
    public OrderResponse getOrder(String userId, String orderNumber) {
        return orderRepository.findByOrderNumberAndUserId(orderNumber, userId)
                .map(OrderResponse::from)
                .orElseThrow(() -> new NotFoundException("Order not found"));
    }

    @Transactional
    public void confirm(String orderNumber) {
        transition(orderNumber, OrderStatus.CONFIRMED, null);
    }

    @Transactional
    public void cancel(String orderNumber, String reason) {
        transition(orderNumber, OrderStatus.CANCELLED, reason);
    }

    /** Idempotent: only a PENDING order changes state, so redelivered replies are ignored. */
    private void transition(String orderNumber, OrderStatus target, String reason) {
        Order order = orderRepository.findByOrderNumber(orderNumber).orElse(null);
        if (order == null) {
            log.warn("Stock reservation result for unknown order {}", orderNumber);
            return;
        }
        if (order.getStatus() != OrderStatus.PENDING) {
            log.info("Order {} already {}, ignoring {}", orderNumber, order.getStatus(), target);
            return;
        }
        order.setStatus(target);
        order.setStatusReason(reason);
        log.info("Order {} -> {}{}", orderNumber, target, reason != null ? " (" + reason + ")" : "");
    }
}
