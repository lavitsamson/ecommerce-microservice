package com.ecommerce.orderservice;

import com.ecommerce.orderservice.client.CartServiceClient;
import com.ecommerce.orderservice.dto.CartResponse;
import com.ecommerce.orderservice.security.TestTokens;
import org.springframework.http.HttpHeaders;
import com.ecommerce.orderservice.client.InventoryServiceClient;
import com.ecommerce.orderservice.client.ProductServiceClient;
import com.ecommerce.orderservice.dto.InventoryResponse;
import com.ecommerce.orderservice.dto.ProductPriceResponse;
import com.ecommerce.orderservice.config.KafkaTopicConfig;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.outbox.OutboxRepository;
import com.ecommerce.orderservice.repository.OrderRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The order side of the saga with real MySQL and Kafka: placing an order emits order-placed through the
 * outbox; inventory's reply (sent here by hand) moves the order to AWAITING_PAYMENT, with a payment
 * request, or cancels it; payment-service's reply (also by hand) confirms or cancels it. Every final
 * state is announced on order-status, and a customer cancellation emits order-cancelled.
 * product-service, inventory-service and cart-service are replaced by mocks of their Feign clients.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderSagaIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private OutboxRepository outboxRepository;
    @Autowired
    private KafkaConnectionDetails kafka;

    @MockitoBean
    private ProductServiceClient productServiceClient;
    @MockitoBean
    private InventoryServiceClient inventoryServiceClient;
    @MockitoBean
    private CartServiceClient cartServiceClient;

    private KafkaProducer<String, String> producer;
    private KafkaConsumer<String, String> consumer;
    /** Everything read so far, per topic; tests pick their order's messages by key. */
    private final Map<String, List<ConsumerRecord<String, String>>> received = new java.util.HashMap<>();

    @BeforeEach
    void connect() {
        String servers = String.join(",", kafka.getBootstrapServers());
        producer = new KafkaProducer<>(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, servers),
                new StringSerializer(), new StringSerializer());
        consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, servers,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
        ), new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(KafkaTopicConfig.ORDER_EVENTS_TOPIC, KafkaTopicConfig.PAYMENT_REQUESTS_TOPIC,
                KafkaTopicConfig.ORDER_STATUS_TOPIC));

        when(productServiceClient.getPrices(anyList())).thenReturn(List.of(
                new ProductPriceResponse("A", new BigDecimal("2.50"))));
        when(inventoryServiceClient.isInStock(anyList())).thenReturn(List.of(new InventoryResponse("A", true, 10)));
    }

    @AfterEach
    void disconnect() {
        producer.close();
        consumer.close();
    }

    private String placeOrder(String userId) throws Exception {
        String response = mvc.perform(post("/api/order").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderLineItemsDtoList\": [{\"skuCode\": \"A\", \"quantity\": 2}]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("orderNumber").asText();
    }

    /** The messages on a topic for one order, in order; waits until {@code expected} have arrived. */
    private List<ConsumerRecord<String, String>> records(String topic, String orderNumber, int expected) {
        Instant deadline = Instant.now().plusSeconds(30);
        List<ConsumerRecord<String, String>> found = forOrder(topic, orderNumber);
        while (Instant.now().isBefore(deadline) && found.size() < expected) {
            consumer.poll(Duration.ofMillis(250))
                    .forEach(r -> received.computeIfAbsent(r.topic(), t -> new ArrayList<>()).add(r));
            found = forOrder(topic, orderNumber);
        }
        assertThat(found).as("%s messages for %s", topic, orderNumber).hasSize(expected);
        return found;
    }

    private List<ConsumerRecord<String, String>> forOrder(String topic, String orderNumber) {
        return received.getOrDefault(topic, List.of()).stream().filter(r -> orderNumber.equals(r.key())).toList();
    }

    private List<ConsumerRecord<String, String>> orderEventRecords(String orderNumber, int expected) {
        return records(KafkaTopicConfig.ORDER_EVENTS_TOPIC, orderNumber, expected);
    }

    private static String typeId(ConsumerRecord<String, String> record) {
        Header type = record.headers().lastHeader("__TypeId__");
        return new String(type.value(), StandardCharsets.UTF_8);
    }

    /** A reply from inventory-service. */
    private void reply(String orderNumber, String typeId, Map<String, Object> payload) throws Exception {
        send(KafkaTopicConfig.STOCK_RESERVATION_RESULT_TOPIC, orderNumber, typeId, payload);
    }

    /** A reply from payment-service. */
    private void paymentReply(String orderNumber, String typeId, Map<String, Object> payload) throws Exception {
        send(KafkaTopicConfig.PAYMENT_RESULTS_TOPIC, orderNumber, typeId, payload);
    }

    private void send(String topic, String orderNumber, String typeId, Map<String, Object> payload) throws Exception {
        var record = new ProducerRecord<>(topic, orderNumber, json.writeValueAsString(payload));
        record.headers().add("__TypeId__", typeId.getBytes(StandardCharsets.UTF_8));
        producer.send(record).get();
    }

    /** Waits until the order leaves {@code from}; returns its status then (or {@code from} after 30 s). */
    private OrderStatus awaitStatusOtherThan(String orderNumber, OrderStatus from) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline)) {
            OrderStatus status = orderRepository.findByOrderNumber(orderNumber).orElseThrow().getStatus();
            if (status != from) {
                return status;
            }
            Thread.sleep(200);
        }
        return from;
    }

    private OrderStatus awaitStatusOtherThanPending(String orderNumber) throws InterruptedException {
        return awaitStatusOtherThan(orderNumber, OrderStatus.PENDING);
    }

    /** Both saga steps succeed. */
    private void reserveAndPay(String orderNumber) throws Exception {
        reply(orderNumber, "stockReserved", Map.of("orderNumber", orderNumber));
        assertThat(awaitStatusOtherThanPending(orderNumber)).isEqualTo(OrderStatus.AWAITING_PAYMENT);
        paymentReply(orderNumber, "paymentCompleted", Map.of("orderNumber", orderNumber));
        assertThat(awaitStatusOtherThan(orderNumber, OrderStatus.AWAITING_PAYMENT)).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test
    void placedOrderIsAnnouncedWithTheLogicalTypeId() throws Exception {
        String orderNumber = placeOrder("42");

        ConsumerRecord<String, String> record = orderEventRecords(orderNumber, 1).get(0);
        assertThat(typeId(record)).isEqualTo("orderPlaced");

        JsonNode body = json.readTree(record.value());
        assertThat(body.get("orderNumber").asText()).isEqualTo(orderNumber);
        assertThat(body.get("items").get(0).get("skuCode").asText()).isEqualTo("A");
        assertThat(body.get("items").get(0).get("quantity").asInt()).isEqualTo(2);
    }

    @Test
    void reservedStockRequestsThePaymentAndACompletedPaymentConfirmsTheOrder() throws Exception {
        String orderNumber = placeOrder("42");

        reply(orderNumber, "stockReserved", Map.of("orderNumber", orderNumber));
        assertThat(awaitStatusOtherThanPending(orderNumber)).isEqualTo(OrderStatus.AWAITING_PAYMENT);

        ConsumerRecord<String, String> request = records(KafkaTopicConfig.PAYMENT_REQUESTS_TOPIC, orderNumber, 1).get(0);
        assertThat(typeId(request)).isEqualTo("paymentRequested");
        JsonNode body = json.readTree(request.value());
        assertThat(body.get("userId").asText()).isEqualTo("42");
        assertThat(body.get("amount").decimalValue()).isEqualByComparingTo("5.00");

        paymentReply(orderNumber, "paymentCompleted", Map.of("orderNumber", orderNumber));
        assertThat(awaitStatusOtherThan(orderNumber, OrderStatus.AWAITING_PAYMENT)).isEqualTo(OrderStatus.CONFIRMED);
        mvc.perform(get("/api/order/" + orderNumber).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(jsonPath("$.status").value("CONFIRMED"));

        // notification-service is told, with the address from the token.
        ConsumerRecord<String, String> announced = records(KafkaTopicConfig.ORDER_STATUS_TOPIC, orderNumber, 1).get(0);
        assertThat(typeId(announced)).isEqualTo("orderStatusChanged");
        JsonNode status = json.readTree(announced.value());
        assertThat(status.get("status").asText()).isEqualTo("CONFIRMED");
        assertThat(status.get("email").asText()).isEqualTo("user42@example.com");
        assertThat(status.get("totalAmount").decimalValue()).isEqualByComparingTo("5.00");
        assertThat(status.get("items").get(0).get("skuCode").asText()).isEqualTo("A");
    }

    @Test
    void aFailedPaymentCancelsTheOrderAndTellsInventoryToPutTheStockBack() throws Exception {
        String orderNumber = placeOrder("42");
        reply(orderNumber, "stockReserved", Map.of("orderNumber", orderNumber));
        assertThat(awaitStatusOtherThanPending(orderNumber)).isEqualTo(OrderStatus.AWAITING_PAYMENT);

        paymentReply(orderNumber, "paymentFailed", Map.of("orderNumber", orderNumber, "reason", "Payment declined"));

        assertThat(awaitStatusOtherThan(orderNumber, OrderStatus.AWAITING_PAYMENT)).isEqualTo(OrderStatus.CANCELLED);
        assertThat(orderEventRecords(orderNumber, 2)).extracting(OrderSagaIntegrationTest::typeId)
                .containsExactly("orderPlaced", "orderCancelled");
        JsonNode status = json.readTree(records(KafkaTopicConfig.ORDER_STATUS_TOPIC, orderNumber, 1).get(0).value());
        assertThat(status.get("status").asText()).isEqualTo("CANCELLED");
        assertThat(status.get("reason").asText()).isEqualTo("Payment declined");
    }

    @Test
    void rejectedReplyCancelsTheOrderWithTheReasonAndLaterRepliesAreIgnored() throws Exception {
        String orderNumber = placeOrder("42");

        reply(orderNumber, "stockRejected", Map.of("orderNumber", orderNumber, "reason", "Insufficient stock for A"));
        assertThat(awaitStatusOtherThanPending(orderNumber)).isEqualTo(OrderStatus.CANCELLED);

        // A late, contradictory reply must not resurrect a cancelled order.
        reply(orderNumber, "stockReserved", Map.of("orderNumber", orderNumber));
        String marker = placeOrder("42");
        reply(marker, "stockReserved", Map.of("orderNumber", marker));
        assertThat(awaitStatusOtherThanPending(marker)).isEqualTo(OrderStatus.AWAITING_PAYMENT); // later message processed
        assertThat(forOrder(KafkaTopicConfig.PAYMENT_REQUESTS_TOPIC, orderNumber)).isEmpty();

        mvc.perform(get("/api/order/" + orderNumber).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.statusReason").value("Insufficient stock for A"));
    }

    @Test
    void sentMessagesLeaveTheOutbox() throws Exception {
        String orderNumber = placeOrder("42");
        orderEventRecords(orderNumber, 1);

        Instant deadline = Instant.now().plusSeconds(10);
        while (outboxRepository.count() > 0 && Instant.now().isBefore(deadline)) {
            Thread.sleep(100);
        }
        assertThat(outboxRepository.count()).isZero();
    }

    @Test
    void customerCancelsAConfirmedOrderAndInventoryAndPaymentAreTold() throws Exception {
        String orderNumber = placeOrder("42");
        reserveAndPay(orderNumber);

        mvc.perform(post("/api/order/" + orderNumber + "/cancel").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.statusReason").value("Cancelled by customer"));
        mvc.perform(post("/api/order/" + orderNumber + "/cancel").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isConflict());
        mvc.perform(post("/api/order/" + orderNumber + "/cancel").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("someone-else")))
                .andExpect(status().isNotFound());

        // Placed, then cancelled, on the same topic and key: inventory sees them in this order.
        List<ConsumerRecord<String, String>> records = orderEventRecords(orderNumber, 2);
        assertThat(records).extracting(OrderSagaIntegrationTest::typeId).containsExactly("orderPlaced", "orderCancelled");
        JsonNode cancelled = json.readTree(records.get(1).value());
        assertThat(cancelled.get("orderNumber").asText()).isEqualTo(orderNumber);
        assertThat(cancelled.get("items").get(0).get("skuCode").asText()).isEqualTo("A");
        assertThat(cancelled.get("items").get(0).get("quantity").asInt()).isEqualTo(2);
    }

    @Test
    void apiDescriptionHidesTheGatewayIdentityHeaderAndRequiresAToken() throws Exception {
        String spec = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Order service"))
                .andExpect(jsonPath("$.servers[0].url").value("/"))
                .andExpect(jsonPath("$.components.securitySchemes.bearer.scheme").value("bearer"))
                .andExpect(jsonPath("$.security[0].bearer").exists())
                .andExpect(jsonPath("$.paths['/api/order/{orderNumber}/cancel'].post.summary").value("Cancel one of my orders"))
                .andExpect(jsonPath("$.paths['/api/order'].post.responses['201']").exists())
                .andReturn().getResponse().getContentAsString();
        assertThat(spec).doesNotContain("X-User-Id");
    }

    @Test
    void checkoutOrdersTheCartAndTellsCartServiceWhoseCartItWas() throws Exception {
        when(cartServiceClient.getCart()).thenReturn(new CartResponse("77", List.of(new CartResponse.Item("A", 2))));

        String response = mvc.perform(post("/api/order/checkout").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("77")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.items[0].skuCode").value("A"))
                .andExpect(jsonPath("$.items[0].quantity").value(2))
                .andReturn().getResponse().getContentAsString();
        String orderNumber = json.readTree(response).get("orderNumber").asText();

        JsonNode placed = json.readTree(orderEventRecords(orderNumber, 1).get(0).value());
        assertThat(placed.get("userId").asText()).isEqualTo("77");
        assertThat(placed.get("fromCart").asBoolean()).isTrue();
    }

    @Test
    void ordersAreOnlyVisibleToTheirOwner() throws Exception {
        String orderNumber = placeOrder("owner-" + UUID.randomUUID());

        mvc.perform(get("/api/order/" + orderNumber).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("someone-else")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/order").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("someone-else-" + UUID.randomUUID())))
                .andExpect(jsonPath("$").isEmpty());
    }
}
