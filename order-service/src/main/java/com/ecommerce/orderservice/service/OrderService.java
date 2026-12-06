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
import com.ecommerce.orderservice.event.OrderStatusChangedEvent;
import com.ecommerce.orderservice.event.PaymentRequestedEvent;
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
 * Orders follow a choreographed saga. Every message goes through the outbox, in the transaction that
 * changes the order, so a message is sent if and only if the change committed.
 * <ol>
 *   <li>{@link #placeOrder}: prices from product-service, a quick stock pre-check, then the order is
 *       stored as PENDING and an order-placed event is queued.</li>
 *   <li>inventory-service reserves the stock atomically and replies: {@link #stockReserved} moves the
 *       order to AWAITING_PAYMENT and asks payment-service for the payment; {@link #stockRejected}
 *       cancels it.</li>
 *   <li>payment-service charges the total and replies: {@link #paymentCompleted} confirms the order;
 *       {@link #paymentFailed} cancels it and sends order-cancelled, so inventory-service puts the
 *       stock back (the compensating step).</li>
 * </ol>
 * The pre-check only gives the client a fast, clear error; the reservation in inventory-service
 * is what actually guarantees stock is never oversold.
 * <p>
 * The customer can cancel an order ({@link #cancelByCustomer}); inventory-service then puts the
 * reserved stock back and payment-service refunds a captured payment.
 * <p>
 * Whenever an order ends up CONFIRMED or CANCELLED, order-status tells notification-service, which
 * emails the customer.
 * <p>
 * Metric {@code orders{event=placed|confirmed|rejected|declined|cancelled}} counts the orders through
 * these steps (rejected: no stock; declined: payment failed; cancelled: by the customer).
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

    /** @param email the customer's address for notifications; may be null */
    @Transactional
    public OrderResponse placeOrder(String userId, String email, OrderRequest orderRequest) {
        return place(userId, email, orderRequest, false);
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
    public OrderResponse checkout(String userId, String email) {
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
        return place(userId, email, request, true);
    }

    private OrderResponse place(String userId, String email, OrderRequest orderRequest, boolean fromCart) {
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
                .userEmail(email)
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
     * The owner cancels an order that is not cancelled yet. The order row is locked, so a saga reply
     * arriving at the same moment either lands first (and the cancellation then undoes what it did)
     * or finds the order cancelled and is ignored.
     * <p>
     * order-cancelled tells inventory-service to put the reserved stock back and payment-service to
     * refund a captured payment. Each handles every case: a payment requested but not yet processed
     * is never charged, since payment-service records the cancellation first.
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
        announceStatus(order);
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

    /** Stock reserved: the order waits for its payment, which is requested now. */
    @Transactional
    public void stockReserved(String orderNumber) {
        Order order = transition(orderNumber, OrderStatus.PENDING, OrderStatus.AWAITING_PAYMENT, null);
        if (order != null) {
            outbox.add(KafkaTopicConfig.PAYMENT_REQUESTS_TOPIC, orderNumber, PaymentRequestedEvent.TYPE,
                    new PaymentRequestedEvent(orderNumber, order.getUserId(), order.getTotalAmount()));
        }
    }

    /** No stock reserved: nothing to undo, the order is cancelled. */
    @Transactional
    public void stockRejected(String orderNumber, String reason) {
        Order order = transition(orderNumber, OrderStatus.PENDING, OrderStatus.CANCELLED, reason);
        if (order != null) {
            announceStatus(order);
            count("rejected");
        }
    }

    /** Paid: the order is confirmed. */
    @Transactional
    public void paymentCompleted(String orderNumber) {
        Order order = transition(orderNumber, OrderStatus.AWAITING_PAYMENT, OrderStatus.CONFIRMED, null);
        if (order != null) {
            announceStatus(order);
            count("confirmed");
        }
    }

    /**
     * Not paid: the order is cancelled and order-cancelled sent, so inventory-service puts the reserved
     * stock back. payment-service charged nothing, so there is nothing to refund.
     */
    @Transactional
    public void paymentFailed(String orderNumber, String reason) {
        Order order = transition(orderNumber, OrderStatus.AWAITING_PAYMENT, OrderStatus.CANCELLED, reason);
        if (order != null) {
            outbox.add(KafkaTopicConfig.ORDER_EVENTS_TOPIC, orderNumber, OrderCancelledEvent.TYPE,
                    new OrderCancelledEvent(orderNumber, items(order)));
            announceStatus(order);
            count("declined");
        }
    }

    /**
     * Moves the order from {@code from} to {@code to}, under the row lock. Idempotent: an order in any
     * other state is left alone, so redelivered replies, and replies for an order the customer has
     * cancelled meanwhile, are ignored.
     *
     * @return the order if it moved, null if the reply was ignored
     */
    private Order transition(String orderNumber, OrderStatus from, OrderStatus to, String reason) {
        Order order = orderRepository.lockByOrderNumber(orderNumber).orElse(null);
        if (order == null) {
            log.warn("Saga reply for unknown order {}", orderNumber);
            return null;
        }
        if (order.getStatus() != from) {
            log.info("Order {} is {}, ignoring the move to {}", orderNumber, order.getStatus(), to);
            return null;
        }
        order.setStatus(to);
        order.setStatusReason(reason);
        log.info("Order {} {} -> {}{}", orderNumber, from, to, reason != null ? " (" + reason + ")" : "");
        return order;
    }

    /** Tells notification-service that the order reached a final state (CONFIRMED or CANCELLED). */
    private void announceStatus(Order order) {
        outbox.add(KafkaTopicConfig.ORDER_STATUS_TOPIC, order.getOrderNumber(), OrderStatusChangedEvent.TYPE,
                OrderStatusChangedEvent.of(order));
    }

    private void count(String event) {
        meters.counter("orders", "event", event).increment();
    }
}
