package com.ecommerce.notificationservice;

import com.ecommerce.notificationservice.repository.NotificationRepository;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Events sent as order-service sends them (JSON with a logical type id) end up as emails in Mailpit.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class NotificationIntegrationTest {

    @Autowired
    private ObjectMapper json;
    @Autowired
    private KafkaConnectionDetails kafka;
    @Autowired
    private NotificationRepository repository;
    @Value("${mailpit.api}")
    private String mailpitApi;

    private KafkaProducer<String, String> producer;

    @BeforeEach
    void connect() {
        producer = new KafkaProducer<>(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", kafka.getBootstrapServers())),
                new StringSerializer(), new StringSerializer());
    }

    @AfterEach
    void disconnect() {
        producer.close();
    }

    private void statusChanged(String orderNumber, String email, String status, String reason) throws Exception {
        Map<String, Object> payload = new HashMap<>();
        payload.put("orderNumber", orderNumber);
        payload.put("userId", "42");
        payload.put("email", email);
        payload.put("status", status);
        payload.put("reason", reason);
        payload.put("totalAmount", new BigDecimal("919.50"));
        payload.put("items", List.of(Map.of("skuCode", "PHONE", "quantity", 2, "price", new BigDecimal("450.00")),
                Map.of("skuCode", "CASE", "quantity", 1, "price", new BigDecimal("19.50"))));
        var record = new ProducerRecord<>("order-status", orderNumber, json.writeValueAsString(payload));
        record.headers().add("__TypeId__", "orderStatusChanged".getBytes(StandardCharsets.UTF_8));
        producer.send(record).get();
    }

    /** Messages in Mailpit sent to {@code address}; waits until at least {@code expected} are there. */
    private List<JsonNode> inbox(String address, int expected) throws InterruptedException {
        RestClient mailpit = RestClient.create(mailpitApi);
        Instant deadline = Instant.now().plusSeconds(30);
        List<JsonNode> found = List.of();
        while (Instant.now().isBefore(deadline)) {
            JsonNode messages = json.readTree(mailpit.get().uri("/api/v1/messages?limit=500").retrieve().body(String.class))
                    .get("messages");
            List<JsonNode> matching = new ArrayList<>();
            messages.forEach(m -> m.get("To").forEach(to -> {
                if (address.equals(to.get("Address").asText())) {
                    matching.add(m);
                }
            }));
            found = matching;
            if (found.size() >= expected) {
                break;
            }
            Thread.sleep(200);
        }
        return found;
    }

    private String text(JsonNode message) {
        return json.readTree(RestClient.create(mailpitApi).get()
                .uri("/api/v1/message/{id}", message.get("ID").asText()).retrieve().body(String.class)).get("Text").asText();
    }

    private static String unique(String name) {
        return name + "-" + UUID.randomUUID() + "@example.com";
    }

    @Test
    void aConfirmedOrderIsEmailedWithItsLinesAndTotal() throws Exception {
        String order = UUID.randomUUID().toString();
        String address = unique("alice");

        statusChanged(order, address, "CONFIRMED", null);

        List<JsonNode> mails = inbox(address, 1);
        assertThat(mails).hasSize(1);
        assertThat(mails.get(0).get("Subject").asText()).isEqualTo("Your order " + order + " is confirmed");
        assertThat(mails.get(0).get("From").get("Address").asText()).isEqualTo("orders@shop.example");
        assertThat(text(mails.get(0))).contains("2 x PHONE at 450.00", "1 x CASE at 19.50", "Total: 919.50");
    }

    @Test
    void aCancelledOrderIsEmailedWithTheReason() throws Exception {
        String order = UUID.randomUUID().toString();
        String address = unique("bob");

        statusChanged(order, address, "CANCELLED", "Payment declined");

        List<JsonNode> mails = inbox(address, 1);
        assertThat(mails.get(0).get("Subject").asText()).isEqualTo("Your order " + order + " was cancelled");
        assertThat(text(mails.get(0))).contains("your order was cancelled: Payment declined.");
    }

    @Test
    void aRedeliveredEventIsEmailedOnceButEachStatusIsEmailed() throws Exception {
        String order = UUID.randomUUID().toString();
        String address = unique("carol");

        statusChanged(order, address, "CONFIRMED", null);
        statusChanged(order, address, "CONFIRMED", null); // redelivered
        statusChanged(order, address, "CANCELLED", "Cancelled by customer");

        // Same key, so handled in order: once the cancellation's email is there, the duplicate was handled.
        List<JsonNode> mails = inbox(address, 2);
        assertThat(mails).extracting(m -> m.get("Subject").asText()).containsExactlyInAnyOrder(
                "Your order " + order + " is confirmed", "Your order " + order + " was cancelled");
        assertThat(repository.existsByOrderNumberAndOrderStatus(order, "CANCELLED")).isTrue();
    }

    @Test
    void anOrderWithoutAnAddressIsSkippedAndDoesNotBlockLaterOnes() throws Exception {
        String order = UUID.randomUUID().toString();
        statusChanged(order, null, "CONFIRMED", null);
        // Same order number, so the same partition: processed after the first.
        String address = unique("dave");
        statusChanged(order, address, "CANCELLED", "Cancelled by customer");

        assertThat(inbox(address, 1)).hasSize(1);
        assertThat(repository.existsByOrderNumberAndOrderStatus(order, "CONFIRMED")).isFalse();
    }
}
