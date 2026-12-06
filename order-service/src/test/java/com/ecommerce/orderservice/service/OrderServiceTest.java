package com.ecommerce.orderservice.service;

import com.ecommerce.orderservice.client.CartServiceClient;
import com.ecommerce.orderservice.dto.CartResponse;
import com.ecommerce.orderservice.client.InventoryServiceClient;
import com.ecommerce.orderservice.client.ProductServiceClient;
import com.ecommerce.orderservice.dto.InventoryResponse;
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
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrderServiceTest {

    private static final String USER = "42";
    private static final String EMAIL = "user42@example.com";

    @Mock
    private OrderRepository orderRepository;
    @Mock
    private InventoryServiceClient inventoryServiceClient;
    @Mock
    private ProductServiceClient productServiceClient;
    @Mock
    private CartServiceClient cartServiceClient;
    @Mock
    private Outbox outbox;
    @Spy
    private SimpleMeterRegistry meters = new SimpleMeterRegistry();
    @InjectMocks
    private OrderService orderService;

    private static OrderRequest request(Object... skuAndQty) {
        List<OrderLineItemsDto> lines = new ArrayList<>();
        for (int i = 0; i < skuAndQty.length; i += 2) {
            lines.add(new OrderLineItemsDto((String) skuAndQty[i], (Integer) skuAndQty[i + 1]));
        }
        return new OrderRequest(lines);
    }

    private static Order pending(String number) {
        return Order.builder().orderNumber(number).userId(USER).userEmail(EMAIL).status(OrderStatus.PENDING)
                .totalAmount(BigDecimal.TEN).orderDate(LocalDateTime.now())
                .orderLineItemsList(new ArrayList<>(List.of(
                        OrderLineItems.builder().skuCode("A").quantity(2).price(new BigDecimal("5.00")).build())))
                .build();
    }

    private static Order inState(String number, OrderStatus status) {
        Order order = pending(number);
        order.setStatus(status);
        return order;
    }

    @Nested
    class PlaceOrder {

        @Test
        void pricesComeFromProductServiceAndTheTotalIsComputed() {
            when(productServiceClient.getPrices(List.of("A", "B"))).thenReturn(List.of(
                    new ProductPriceResponse("A", new BigDecimal("2.50")),
                    new ProductPriceResponse("B", new BigDecimal("10.00"))));
            when(inventoryServiceClient.isInStock(List.of("A", "B"))).thenReturn(List.of(
                    new InventoryResponse("A", true, 10), new InventoryResponse("B", true, 1)));
            when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

            OrderResponse response = orderService.placeOrder(USER, EMAIL, request("A", 3, "B", 1));

            assertThat(response.status()).isEqualTo(OrderStatus.PENDING);
            assertThat(response.totalAmount()).isEqualByComparingTo("17.50");
            assertThat(response.items()).containsExactly(
                    new OrderResponse.Item("A", new BigDecimal("2.50"), 3),
                    new OrderResponse.Item("B", new BigDecimal("10.00"), 1));
            assertThat(response.orderNumber()).isNotBlank();

            ArgumentCaptor<Order> saved = ArgumentCaptor.forClass(Order.class);
            verify(orderRepository).save(saved.capture());
            assertThat(saved.getValue().getUserId()).isEqualTo(USER);
            assertThat(saved.getValue().getUserEmail()).isEqualTo(EMAIL);

            verify(outbox).add("order-events", response.orderNumber(), "orderPlaced",
                    new OrderPlacedEvent(response.orderNumber(), List.of(
                            new OrderPlacedEvent.Item("A", 3), new OrderPlacedEvent.Item("B", 1)), USER, false));
            assertThat(meters.get("orders").tag("event", "placed").counter().count()).isEqualTo(1);
        }

        @Test
        void duplicateLinesAreMergedAndSkusTrimmed() {
            when(productServiceClient.getPrices(List.of("A"))).thenReturn(
                    List.of(new ProductPriceResponse("A", new BigDecimal("1.00"))));
            when(inventoryServiceClient.isInStock(List.of("A"))).thenReturn(List.of(new InventoryResponse("A", true, 5)));
            when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

            OrderResponse response = orderService.placeOrder(USER, EMAIL, request("A", 2, " A ", 3));

            assertThat(response.items()).containsExactly(new OrderResponse.Item("A", new BigDecimal("1.00"), 5));
            assertThat(response.totalAmount()).isEqualByComparingTo("5.00");
        }

        @Test
        void unknownProductsAreRejectedBeforeCheckingStock() {
            when(productServiceClient.getPrices(List.of("A", "GHOST"))).thenReturn(
                    List.of(new ProductPriceResponse("A", BigDecimal.ONE)));

            assertThatThrownBy(() -> orderService.placeOrder(USER, EMAIL, request("A", 1, "GHOST", 1)))
                    .isInstanceOf(InvalidOrderException.class)
                    .hasMessage("Unknown products: GHOST");
            verifyNoInteractions(inventoryServiceClient, outbox);
            verify(orderRepository, never()).save(any());
        }

        @Test
        void productWithoutAPriceCountsAsUnknown() {
            when(productServiceClient.getPrices(List.of("A"))).thenReturn(List.of(new ProductPriceResponse("A", null)));

            assertThatThrownBy(() -> orderService.placeOrder(USER, EMAIL, request("A", 1)))
                    .isInstanceOf(InvalidOrderException.class);
        }

        @Test
        void insufficientStockIsRejectedAndNothingIsStored() {
            when(productServiceClient.getPrices(anyList())).thenReturn(List.of(
                    new ProductPriceResponse("A", BigDecimal.ONE), new ProductPriceResponse("B", BigDecimal.ONE)));
            // B is missing from the inventory answer: treated as zero stock.
            when(inventoryServiceClient.isInStock(anyList())).thenReturn(List.of(new InventoryResponse("A", true, 2)));

            assertThatThrownBy(() -> orderService.placeOrder(USER, EMAIL, request("A", 3, "B", 1)))
                    .isInstanceOf(OutOfStockException.class)
                    .hasMessage("Insufficient stock for: A, B");
            verify(orderRepository, never()).save(any());
            verifyNoInteractions(outbox);
        }

        @Test
        void mergedQuantityIsWhatTheStockCheckUses() {
            when(productServiceClient.getPrices(anyList())).thenReturn(List.of(new ProductPriceResponse("A", BigDecimal.ONE)));
            when(inventoryServiceClient.isInStock(anyList())).thenReturn(List.of(new InventoryResponse("A", true, 4)));

            assertThatThrownBy(() -> orderService.placeOrder(USER, EMAIL, request("A", 2, "A", 3)))
                    .isInstanceOf(OutOfStockException.class);
        }

        @Test
        void skusInAnyCaseAreOrderedInTheProductsSpellingAsOneLine() {
            when(productServiceClient.getPrices(List.of("sku-1", "SKU-1"))).thenReturn(
                    List.of(new ProductPriceResponse("SKU-1", new BigDecimal("2.00"))));
            when(inventoryServiceClient.isInStock(List.of("SKU-1"))).thenReturn(
                    List.of(new InventoryResponse("SKU-1", true, 10)));
            when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

            OrderResponse response = orderService.placeOrder(USER, EMAIL, request("sku-1", 2, "SKU-1", 1));

            assertThat(response.items()).containsExactly(new OrderResponse.Item("SKU-1", new BigDecimal("2.00"), 3));
            assertThat(response.totalAmount()).isEqualByComparingTo("6.00");
            verify(outbox).add(eq("order-events"), anyString(), eq("orderPlaced"), argThat(e ->
                    ((OrderPlacedEvent) e).items().equals(List.of(new OrderPlacedEvent.Item("SKU-1", 3)))));
        }

        @Test
        void stockCheckMatchesTheInventoryAnswerInAnyCase() {
            when(productServiceClient.getPrices(anyList())).thenReturn(List.of(new ProductPriceResponse("SKU-1", BigDecimal.ONE)));
            // An inventory row stored in another spelling still counts for the product.
            when(inventoryServiceClient.isInStock(List.of("SKU-1"))).thenReturn(List.of(new InventoryResponse("sku-1", true, 1)));

            assertThatThrownBy(() -> orderService.placeOrder(USER, EMAIL, request("SKU-1", 2)))
                    .isInstanceOf(OutOfStockException.class)
                    .hasMessage("Insufficient stock for: SKU-1");
        }
    }

    @Nested
    class Checkout {

        @Test
        void theCartsLinesAreOrderedAndTheEventSaysSo() {
            when(cartServiceClient.getCart()).thenReturn(new CartResponse(USER, List.of(
                    new CartResponse.Item("A", 3), new CartResponse.Item("B", 1))));
            when(productServiceClient.getPrices(List.of("A", "B"))).thenReturn(List.of(
                    new ProductPriceResponse("A", new BigDecimal("2.50")),
                    new ProductPriceResponse("B", new BigDecimal("10.00"))));
            when(inventoryServiceClient.isInStock(List.of("A", "B"))).thenReturn(List.of(
                    new InventoryResponse("A", true, 10), new InventoryResponse("B", true, 1)));
            when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

            OrderResponse response = orderService.checkout(USER, EMAIL);

            assertThat(response.status()).isEqualTo(OrderStatus.PENDING);
            assertThat(response.totalAmount()).isEqualByComparingTo("17.50");
            verify(outbox).add("order-events", response.orderNumber(), "orderPlaced",
                    new OrderPlacedEvent(response.orderNumber(), List.of(
                            new OrderPlacedEvent.Item("A", 3), new OrderPlacedEvent.Item("B", 1)), USER, true));
        }

        @Test
        void anEmptyCartCannotBeOrdered() {
            when(cartServiceClient.getCart()).thenReturn(new CartResponse(USER, List.of()));

            assertThatThrownBy(() -> orderService.checkout(USER, EMAIL))
                    .isInstanceOf(InvalidOrderException.class)
                    .hasMessage("The cart is empty");
            verifyNoInteractions(productServiceClient, inventoryServiceClient, outbox);
        }

        @Test
        void aCartWithMoreLinesThanAnOrderMayHaveIsRejected() {
            List<CartResponse.Item> lines = java.util.stream.IntStream.rangeClosed(1, 51)
                    .mapToObj(i -> new CartResponse.Item("S" + i, 1)).toList();
            when(cartServiceClient.getCart()).thenReturn(new CartResponse(USER, lines));

            assertThatThrownBy(() -> orderService.checkout(USER, EMAIL))
                    .isInstanceOf(InvalidOrderException.class)
                    .hasMessageContaining("at most 50");
            verifyNoInteractions(productServiceClient, outbox);
        }

        @Test
        void outOfStockDuringCheckoutStoresNothing() {
            when(cartServiceClient.getCart()).thenReturn(new CartResponse(USER, List.of(new CartResponse.Item("A", 5))));
            when(productServiceClient.getPrices(anyList())).thenReturn(List.of(new ProductPriceResponse("A", BigDecimal.ONE)));
            when(inventoryServiceClient.isInStock(anyList())).thenReturn(List.of(new InventoryResponse("A", true, 2)));

            assertThatThrownBy(() -> orderService.checkout(USER, EMAIL)).isInstanceOf(OutOfStockException.class);
            verify(orderRepository, never()).save(any());
            verifyNoInteractions(outbox);
        }
    }

    @Nested
    class Reads {

        @Test
        void ownersOrders() {
            when(orderRepository.findByUserIdOrderByOrderDateDesc(USER)).thenReturn(List.of(pending("o-1")));
            assertThat(orderService.getOrders(USER)).extracting(OrderResponse::orderNumber).containsExactly("o-1");
        }

        @Test
        void someoneElsesOrderIsNotFound() {
            when(orderRepository.findByOrderNumberAndUserId("o-1", "intruder")).thenReturn(Optional.empty());
            assertThatThrownBy(() -> orderService.getOrder("intruder", "o-1")).isInstanceOf(NotFoundException.class);
        }

        @Test
        void ownOrder() {
            when(orderRepository.findByOrderNumberAndUserId("o-1", USER)).thenReturn(Optional.of(pending("o-1")));
            assertThat(orderService.getOrder(USER, "o-1").status()).isEqualTo(OrderStatus.PENDING);
        }
    }

    @Nested
    class SagaReplies {

        @Test
        void reservedStockMovesTheOrderToAwaitingPaymentAndRequestsThePayment() {
            Order order = pending("o-1");
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.stockReserved("o-1");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.AWAITING_PAYMENT);
            verify(outbox).add("payment-requests", "o-1", "paymentRequested",
                    new PaymentRequestedEvent("o-1", USER, BigDecimal.TEN));
            verify(outbox, never()).add(eq("order-status"), any(), any(), any()); // not final yet
        }

        @Test
        void rejectedStockCancelsTheOrderWithTheReasonAndTellsTheCustomer() {
            Order order = pending("o-1");
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.stockRejected("o-1", "Insufficient stock for A");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(order.getStatusReason()).isEqualTo("Insufficient stock for A");
            verify(outbox).add("order-status", "o-1", "orderStatusChanged", new OrderStatusChangedEvent(
                    "o-1", USER, EMAIL, OrderStatus.CANCELLED, "Insufficient stock for A", BigDecimal.TEN,
                    List.of(new OrderStatusChangedEvent.Line("A", 2, new BigDecimal("5.00")))));
            // Nothing was reserved, so nothing to put back, and no payment was requested.
            verify(outbox, never()).add(eq("order-events"), any(), any(), any());
            verify(outbox, never()).add(eq("payment-requests"), any(), any(), any());
            assertThat(meters.get("orders").tag("event", "rejected").counter().count()).isEqualTo(1);
        }

        @Test
        void completedPaymentConfirmsTheOrderAndTellsTheCustomer() {
            Order order = inState("o-1", OrderStatus.AWAITING_PAYMENT);
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.paymentCompleted("o-1");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
            assertThat(order.getStatusReason()).isNull();
            verify(outbox).add(eq("order-status"), eq("o-1"), eq("orderStatusChanged"),
                    argThat(e -> ((OrderStatusChangedEvent) e).status() == OrderStatus.CONFIRMED));
            assertThat(meters.get("orders").tag("event", "confirmed").counter().count()).isEqualTo(1);
        }

        @Test
        void failedPaymentCancelsTheOrderAndPutsTheStockBack() {
            Order order = inState("o-1", OrderStatus.AWAITING_PAYMENT);
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.paymentFailed("o-1", "Payment declined");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(order.getStatusReason()).isEqualTo("Payment declined");
            verify(outbox).add("order-events", "o-1", "orderCancelled",
                    new OrderCancelledEvent("o-1", List.of(new OrderPlacedEvent.Item("A", 2))));
            verify(outbox).add(eq("order-status"), eq("o-1"), eq("orderStatusChanged"),
                    argThat(e -> "Payment declined".equals(((OrderStatusChangedEvent) e).reason())));
            assertThat(meters.get("orders").tag("event", "declined").counter().count()).isEqualTo(1);
        }

        @Test
        void aPaymentReplyBeforeTheStockReplyIsIgnored() {
            Order order = pending("o-1");
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.paymentCompleted("o-1");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.PENDING);
            verifyNoInteractions(outbox);
        }

        @Test
        void aFinishedOrderIgnoresLaterReplies() {
            Order order = inState("o-1", OrderStatus.CONFIRMED);
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.stockRejected("o-1", "late duplicate");
            orderService.stockReserved("o-1");
            orderService.paymentFailed("o-1", "late duplicate");
            orderService.paymentCompleted("o-1");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
            assertThat(order.getStatusReason()).isNull();
            verifyNoInteractions(outbox);
            assertThat(meters.find("orders").counter()).isNull(); // nothing counted
        }

        @Test
        void aRedeliveredStockReplyRequestsThePaymentOnlyOnce() {
            Order order = pending("o-1");
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.stockReserved("o-1");
            orderService.stockReserved("o-1");

            verify(outbox).add(eq("payment-requests"), any(), any(), any());
        }

        @Test
        void replyForUnknownOrderIsIgnored() {
            when(orderRepository.lockByOrderNumber("ghost")).thenReturn(Optional.empty());
            orderService.stockReserved("ghost"); // no exception: the message must not be retried forever
            orderService.paymentCompleted("ghost");
            verifyNoInteractions(outbox);
        }
    }

    @Nested
    class CustomerCancellation {

        private Order withLines(OrderStatus status) {
            Order order = pending("o-1");
            order.setStatus(status);
            order.setOrderLineItemsList(List.of(
                    OrderLineItems.builder().skuCode("A").quantity(2).price(BigDecimal.ONE).build(),
                    OrderLineItems.builder().skuCode("B").quantity(1).price(BigDecimal.ONE).build()));
            return order;
        }

        @Test
        void confirmedOrderIsCancelledAndInventoryIsToldWhatToPutBack() {
            Order order = withLines(OrderStatus.CONFIRMED);
            when(orderRepository.lockByOrderNumberAndUserId("o-1", USER)).thenReturn(Optional.of(order));

            OrderResponse response = orderService.cancelByCustomer(USER, "o-1");

            assertThat(response.status()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(response.statusReason()).isEqualTo("Cancelled by customer");
            verify(outbox).add("order-events", "o-1", "orderCancelled", new OrderCancelledEvent("o-1", List.of(
                    new OrderPlacedEvent.Item("A", 2), new OrderPlacedEvent.Item("B", 1))));
            verify(outbox).add(eq("order-status"), eq("o-1"), eq("orderStatusChanged"),
                    argThat(e -> "Cancelled by customer".equals(((OrderStatusChangedEvent) e).reason())));
            assertThat(meters.get("orders").tag("event", "cancelled").counter().count()).isEqualTo(1);
        }

        @Test
        void theStoredOrderNumberIsUsedNotTheRequestsSpelling() {
            Order order = withLines(OrderStatus.CONFIRMED);
            when(orderRepository.lockByOrderNumberAndUserId("O-1", USER)).thenReturn(Optional.of(order));

            orderService.cancelByCustomer(USER, "O-1");

            verify(outbox).add(eq("order-events"), eq("o-1"), eq("orderCancelled"),
                    argThat(e -> ((OrderCancelledEvent) e).orderNumber().equals("o-1")));
        }

        @ParameterizedTest
        @EnumSource(value = OrderStatus.class, names = {"PENDING", "AWAITING_PAYMENT"})
        void anOrderStillInTheSagaCanBeCancelledToo(OrderStatus status) {
            Order order = withLines(status);
            when(orderRepository.lockByOrderNumberAndUserId("o-1", USER)).thenReturn(Optional.of(order));

            orderService.cancelByCustomer(USER, "o-1");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            verify(outbox).add(eq("order-events"), eq("o-1"), eq("orderCancelled"), any());
        }

        @Test
        void alreadyCancelledOrderIsAConflictAndSendsNothing() {
            Order order = withLines(OrderStatus.CANCELLED);
            order.setStatusReason("Insufficient stock for A");
            when(orderRepository.lockByOrderNumberAndUserId("o-1", USER)).thenReturn(Optional.of(order));

            assertThatThrownBy(() -> orderService.cancelByCustomer(USER, "o-1"))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Order is already cancelled");
            assertThat(order.getStatusReason()).isEqualTo("Insufficient stock for A");
            verifyNoInteractions(outbox);
        }

        @Test
        void someoneElsesOrderIsNotFound() {
            when(orderRepository.lockByOrderNumberAndUserId("o-1", "intruder")).thenReturn(Optional.empty());

            assertThatThrownBy(() -> orderService.cancelByCustomer("intruder", "o-1"))
                    .isInstanceOf(NotFoundException.class);
            verifyNoInteractions(outbox);
        }

        @Test
        void sagaRepliesAfterTheCancellationAreIgnored() {
            Order order = withLines(OrderStatus.PENDING);
            when(orderRepository.lockByOrderNumberAndUserId("o-1", USER)).thenReturn(Optional.of(order));
            when(orderRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(order));

            orderService.cancelByCustomer(USER, "o-1");
            orderService.stockReserved("o-1");
            orderService.paymentCompleted("o-1");

            assertThat(order.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            assertThat(order.getStatusReason()).isEqualTo("Cancelled by customer");
            verify(outbox, never()).add(eq("payment-requests"), any(), any(), any());
        }
    }
}
