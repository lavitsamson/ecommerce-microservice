package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.CartServiceClient;
import com.ecommerce.orderservice.client.InventoryServiceClient;
import com.ecommerce.orderservice.client.ProductServiceClient;
import com.ecommerce.orderservice.config.KafkaTopicConfig;
import com.ecommerce.orderservice.dto.CartResponse;
import com.ecommerce.orderservice.dto.OrderLineItemsDto;
import com.ecommerce.orderservice.dto.OrderRequest;
import com.ecommerce.orderservice.dto.OrderResponse;
import com.ecommerce.orderservice.dto.ProductPriceResponse;
import com.ecommerce.orderservice.event.OrderCancelledEvent;
import com.ecommerce.orderservice.event.OrderPlacedEvent;
import com.ecommerce.orderservice.exception.ConflictException;
import com.ecommerce.orderservice.exception.InvalidOrderException;
import com.ecommerce.orderservice.exception.NotFoundException;
import com.ecommerce.orderservice.exception.OutOfStockException;
import com.ecommerce.orderservice.model.Order;
import com.ecommerce.orderservice.model.OrderLineItems;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.outbox.Outbox;
import com.ecommerce.orderservice.repository.OrderRepository;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Orders follow a choreographed saga:
 * <ol>
 *   <li>{@link #placeOrder}: prices from product-service, a quick stock pre-check, then the order is
 *       stored as PENDING and an order-placed event is queued in the outbox, in the same transaction.</li>
 *   <li>inventory-service reserves the stock atomically and replies.</li>
 *   <li>{@link #confirm} / {@link #cancel} move the order to CONFIRMED or CANCELLED.</li>
 * </ol>
 * The pre-check only gives the client a fast, clear error; the reservation in inventory-service
 * is what actually guarantees stock is never oversold.
 * <p>
 * The customer can cancel an order ({@link #cancelByCustomer}); inventory-service then puts the
 * reserved stock back.
 * <p>
 * Metric {@code orders{event=placed|confirmed|rejected|cancelled}} counts the orders through these steps.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class OrderService {

    static final String CANCELLED_BY_CUSTOMER = "Cancelled by customer";
    /** The same limit as on a request body (OrderRequest). */
    static final int MAX_LINES = 50;

    private final OrderRepository orderRepository;
    private final InventoryServiceClient inventoryServiceClient;
    private final ProductServiceClient productServiceClient;
    private final CartServiceClient cartServiceClient;
    private final Outbox outbox;
    private final MeterRegistry meters;

    @Transactional
    public OrderResponse placeOrder(String userId, OrderRequest orderRequest) {
        return place(userId, orderRequest, false);
    }

    /**
     * Orders everything in the caller's cart, exactly like {@link #placeOrder} with the cart's lines.
     * The cart is not emptied here: the order-placed event says it came from the cart, and
     * cart-service then removes the ordered quantities (once, even if the event is redelivered).
     * That event is sent through the outbox, so the cart is emptied if and only if the order was
     * stored. Items added to the cart meanwhile stay in it.
     *
     * @throws InvalidOrderException if the cart is empty or has more lines than an order may
     */
    @Transactional
    public OrderResponse checkout(String userId) {
        CartResponse cart = cartServiceClient.getCart();
        List<CartResponse.Item> items = cart.items() != null ? cart.items() : List.of();
        if (items.isEmpty()) {
            throw new InvalidOrderException("The cart is empty");
        }
        if (items.size() > MAX_LINES) {
            throw new InvalidOrderException("An order can have at most " + MAX_LINES + " products; the cart has " + items.size());
        }
        OrderRequest request = new OrderRequest(items.stream()
                .map(i -> new OrderLineItemsDto(i.skuCode(), i.quantity()))
                .toList());
        return place(userId, request, true);
    }

    private OrderResponse place(String userId, OrderRequest orderRequest, boolean fromCart) {
        // Prices are taken from product-service, never from the client. SKUs are matched without
        // regard to case (as the databases do) and the order uses each product's own spelling.
        List<String> requestedSkus = orderRequest.getOrderLineItemsDtoList().stream()
                .map(dto -> dto.getSkuCode().trim())
                .distinct()
                .toList();
        Map<String, ProductPriceResponse> products = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        productServiceClient.getPrices(requestedSkus).stream()
                .filter(p -> p.price() != null)
                .forEach(p -> products.putIfAbsent(p.skuCode(), p));
        List<String> unknown = requestedSkus.stream().filter(sku -> !products.containsKey(sku)).toList();
        if (!unknown.isEmpty()) {
            throw new InvalidOrderException("Unknown products: " + String.join(", ", unknown));
        }

        // One line per product: duplicate lines in the request (in any spelling) are summed.
        Map<String, Integer> requested = new LinkedHashMap<>();
        Map<String, BigDecimal> prices = new LinkedHashMap<>();
        for (OrderLineItemsDto dto : orderRequest.getOrderLineItemsDtoList()) {
            ProductPriceResponse product = products.get(dto.getSkuCode().trim());
            requested.merge(product.skuCode(), dto.getQuantity(), Integer::sum);
            prices.put(product.skuCode(), product.price());
        }
        List<String> skuCodes = List.copyOf(requested.keySet());

        // Fast pre-check, one call for all SKUs, comparing the requested quantity.
        Map<String, Integer> available = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        inventoryServiceClient.isInStock(skuCodes).forEach(i -> available.putIfAbsent(i.skuCode(), i.quantity()));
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

        // Stored with the order, sent to Kafka by the outbox relay.
        outbox.add(KafkaTopicConfig.ORDER_EVENTS_TOPIC, order.getOrderNumber(), OrderPlacedEvent.TYPE,
                new OrderPlacedEvent(order.getOrderNumber(), items(order), userId, fromCart));
        count("placed");

        return OrderResponse.from(order);
    }

    /**
     * The owner cancels a PENDING or CONFIRMED order. The order row is locked, so a stock reply
     * arriving at the same moment either lands first (and the cancellation then releases the
     * stock it reserved) or finds the order cancelled and is ignored.
     *
     * @throws NotFoundException if the order does not exist or belongs to someone else
     * @throws ConflictException if the order is already cancelled
     */
    @Transactional
    public OrderResponse cancelByCustomer(String userId, String requestedOrderNumber) {
        Order order = orderRepository.lockByOrderNumberAndUserId(requestedOrderNumber, userId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
        // From here on only the stored order number: the request's spelling may differ in case (MySQL
        // matches without regard to it), which would change the Kafka key, and it must not reach the logs.
        String orderNumber = order.getOrderNumber();
        if (order.getStatus() == OrderStatus.CANCELLED) {
            throw new ConflictException("Order is already cancelled");
        }
        log.info("Order {} {} -> CANCELLED by customer", orderNumber, order.getStatus());
        order.setStatus(OrderStatus.CANCELLED);
        order.setStatusReason(CANCELLED_BY_CUSTOMER);
        outbox.add(KafkaTopicConfig.ORDER_EVENTS_TOPIC, orderNumber, OrderCancelledEvent.TYPE,
                new OrderCancelledEvent(orderNumber, items(order)));
        count("cancelled");
        return OrderResponse.from(order);
    }

    private static List<OrderPlacedEvent.Item> items(Order order) {
        return order.getOrderLineItemsList().stream()
                .map(l -> new OrderPlacedEvent.Item(l.getSkuCode(), l.getQuantity()))
                .toList();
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

    /**
     * Idempotent: only a PENDING order changes state, so redelivered replies, and replies for an
     * order the customer has cancelled meanwhile, are ignored. Locked like {@link #cancelByCustomer}.
     */
    private void transition(String orderNumber, OrderStatus target, String reason) {
        Order order = orderRepository.lockByOrderNumber(orderNumber).orElse(null);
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
        count(target == OrderStatus.CONFIRMED ? "confirmed" : "rejected");
        log.info("Order {} -> {}{}", orderNumber, target, reason != null ? " (" + reason + ")" : "");
    }

    private void count(String event) {
        meters.counter("orders", "event", event).increment();
    }
}
