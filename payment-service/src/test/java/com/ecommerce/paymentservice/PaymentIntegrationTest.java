package com.ecommerce.paymentservice;

import com.ecommerce.paymentservice.config.KafkaTopics;
import com.ecommerce.paymentservice.model.Payment;
import com.ecommerce.paymentservice.repository.PaymentRepository;
import com.ecommerce.paymentservice.security.TestTokens;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The payment step with real MySQL and Kafka: requests and cancellations are sent as order-service
 * sends them (JSON with a logical type id), and the replies are read from payment-results.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "payment.simulator.decline-above=100.00")
class PaymentIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private PaymentRepository repository;
    @Autowired
    private KafkaConnectionDetails kafka;

    private KafkaProducer<String, String> producer;
    private KafkaConsumer<String, String> results;
    private final List<ConsumerRecord<String, String>> received = new ArrayList<>();

    @BeforeEach
    void connect() {
        String servers = String.join(",", kafka.getBootstrapServers());
        producer = new KafkaProducer<>(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, servers),
                new StringSerializer(), new StringSerializer());
        results = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, servers,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
        ), new StringDeserializer(), new StringDeserializer());
        results.subscribe(List.of(KafkaTopics.PAYMENT_RESULTS));
    }

    @AfterEach
    void disconnect() {
        producer.close();
        results.close();
    }

    private void send(String topic, String orderNumber, String typeId, Map<String, Object> payload) throws Exception {
        var record = new ProducerRecord<>(topic, orderNumber, json.writeValueAsString(payload));
        record.headers().add("__TypeId__", typeId.getBytes(StandardCharsets.UTF_8));
        producer.send(record).get();
    }

    private void request(String orderNumber, String userId, String amount) throws Exception {
        send(KafkaTopics.PAYMENT_REQUESTS, orderNumber, "paymentRequested",
                Map.of("orderNumber", orderNumber, "userId", userId, "amount", new java.math.BigDecimal(amount)));
    }

    private void cancel(String orderNumber) throws Exception {
        // As order-service sends it: with the lines, which this service ignores.
        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderCancelled",
                Map.of("orderNumber", orderNumber, "items", List.of(Map.of("skuCode", "A", "quantity", 1))));
    }

    /** The replies for one order, in order; waits until {@code expected} have arrived. */
    private List<ConsumerRecord<String, String>> replies(String orderNumber, int expected) {
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline) && forOrder(orderNumber).size() < expected) {
            results.poll(Duration.ofMillis(250)).forEach(received::add);
        }
        assertThat(forOrder(orderNumber)).as("replies for %s", orderNumber).hasSize(expected);
        return forOrder(orderNumber);
    }

    private List<ConsumerRecord<String, String>> forOrder(String orderNumber) {
        return received.stream().filter(r -> orderNumber.equals(r.key())).toList();
    }

    private static String typeId(ConsumerRecord<String, String> record) {
        return new String(record.headers().lastHeader("__TypeId__").value(), StandardCharsets.UTF_8);
    }

    private Payment.Status awaitStatus(String orderNumber, Payment.Status expected) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        Payment.Status status = null;
        while (Instant.now().isBefore(deadline)) {
            status = repository.findByOrderNumber(orderNumber).map(Payment::getStatus).orElse(null);
            if (status == expected) {
                break;
            }
            Thread.sleep(200);
        }
        return status;
    }

    private static String newOrder() {
        return UUID.randomUUID().toString();
    }

    @Test
    void aRequestIsChargedOnceAndAnsweredEveryTime() throws Exception {
        String order = newOrder();

        request(order, "42", "25.00");
        request(order, "42", "25.00"); // redelivered

        List<ConsumerRecord<String, String>> replies = replies(order, 2);
        assertThat(replies).extracting(PaymentIntegrationTest::typeId).containsOnly("paymentCompleted");
        assertThat(json.readTree(replies.get(0).value()).get("orderNumber").asText()).isEqualTo(order);
        assertThat(repository.count()).isPositive();
        assertThat(repository.findByOrderNumberAndUserId(order, "42")).get()
                .extracting(Payment::getStatus).isEqualTo(Payment.Status.CAPTURED);
    }

    @Test
    void anAmountAboveTheLimitIsDeclined() throws Exception {
        String order = newOrder();

        request(order, "42", "100.01");

        ConsumerRecord<String, String> reply = replies(order, 1).get(0);
        assertThat(typeId(reply)).isEqualTo("paymentFailed");
        assertThat(json.readTree(reply.value()).get("reason").asText()).isEqualTo("Payment declined");
    }

    @Test
    void aCancelledOrderIsRefunded() throws Exception {
        String order = newOrder();
        request(order, "42", "25.00");
        replies(order, 1);

        cancel(order);

        assertThat(awaitStatus(order, Payment.Status.REFUNDED)).isEqualTo(Payment.Status.REFUNDED);
    }

    @Test
    void aRequestArrivingAfterTheCancellationIsNotCharged() throws Exception {
        String order = newOrder();
        cancel(order);
        assertThat(awaitStatus(order, Payment.Status.CANCELLED)).isEqualTo(Payment.Status.CANCELLED);

        request(order, "42", "25.00");

        ConsumerRecord<String, String> reply = replies(order, 1).get(0);
        assertThat(typeId(reply)).isEqualTo("paymentFailed");
        assertThat(awaitStatus(order, Payment.Status.CANCELLED)).isEqualTo(Payment.Status.CANCELLED);
    }

    @Test
    void placedOrdersAreIgnored() throws Exception {
        String order = newOrder();
        send(KafkaTopics.ORDER_EVENTS, order, "orderPlaced",
                Map.of("orderNumber", order, "items", List.of(), "userId", "42", "fromCart", false));
        // A later message on the same partition is processed, so the placement was handled (and ignored).
        cancel(order);
        assertThat(awaitStatus(order, Payment.Status.CANCELLED)).isEqualTo(Payment.Status.CANCELLED);
    }

    @Test
    void onlyThePayerCanSeeAPayment() throws Exception {
        String order = newOrder();
        request(order, "42", "25.00");
        replies(order, 1);

        mvc.perform(get("/api/payments/" + order).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CAPTURED"))
                .andExpect(jsonPath("$.amount").value(25.00))
                .andExpect(jsonPath("$.providerReference").doesNotExist());
        mvc.perform(get("/api/payments/" + order).header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("7")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
        mvc.perform(get("/api/payments/" + order)).andExpect(status().isUnauthorized());
    }

    @Test
    void apiDescriptionHidesTheGatewayIdentityHeaderAndRequiresAToken() throws Exception {
        String spec = mvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.info.title").value("Payment service"))
                .andExpect(jsonPath("$.servers[0].url").value("/"))
                .andExpect(jsonPath("$.security[0].bearer").exists())
                .andExpect(jsonPath("$.paths['/api/payments/{orderNumber}'].get.summary").value("The payment for one of my orders"))
                .andReturn().getResponse().getContentAsString();
        assertThat(spec).doesNotContain("X-User-Id");
        JsonNode parsed = json.readTree(spec);
        assertThat(parsed.get("paths").size()).isEqualTo(1);
    }
}
