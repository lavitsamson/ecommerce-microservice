package com.ecommerce.productservice;

import com.ecommerce.productservice.security.AdminMockMvc;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import com.ecommerce.productservice.config.KafkaTopicConfig;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Create / delete through the API with real MySQL and Kafka: the events inventory-service relies on
 * arrive on {@code product-events}, keyed by SKU, with the logical type ids, and only for committed changes.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, AdminMockMvc.class})
class ProductEventsIntegrationTest {

    @Autowired
    private MockMvc mvc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private KafkaConnectionDetails kafka;

    private KafkaConsumer<String, String> consumer;

    @BeforeEach
    void subscribe() {
        consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, String.join(",", kafka.getConsumer().getBootstrapServers()),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
        ), new StringDeserializer(), new StringDeserializer());
        consumer.subscribe(List.of(KafkaTopicConfig.PRODUCT_EVENTS_TOPIC));
    }

    @AfterEach
    void close() {
        consumer.close();
    }

    /** All records for the given key that arrive within the timeout. */
    private List<ConsumerRecord<String, String>> recordsFor(String key, int expected, Duration timeout) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        Instant deadline = Instant.now().plus(timeout);
        while (Instant.now().isBefore(deadline) && found.size() < expected) {
            consumer.poll(Duration.ofMillis(250)).forEach(r -> {
                if (key.equals(r.key())) {
                    found.add(r);
                }
            });
        }
        return found;
    }

    private static String typeId(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader("__TypeId__");
        return header == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private long create(String sku, int initialStock) throws Exception {
        String body = """
                {"name": "Phone", "price": 199.99, "initialStock": %d, "skuCode": "%s"}
                """.formatted(initialStock, sku);
        String response = mvc.perform(post("/api/products").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asLong();
    }

    @Test
    void createAndDeleteAreAnnouncedInOrderWithLogicalTypeIds() throws Exception {
        String sku = "SKU-" + UUID.randomUUID();
        long id = create(sku, 7);
        mvc.perform(delete("/api/products/" + id)).andExpect(status().isNoContent());

        List<ConsumerRecord<String, String>> records = recordsFor(sku, 2, Duration.ofSeconds(30));
        assertThat(records).hasSize(2);

        assertThat(typeId(records.get(0))).isEqualTo("productCreated");
        JsonNode created = json.readTree(records.get(0).value());
        assertThat(created.get("skuCode").asText()).isEqualTo(sku);
        assertThat(created.get("quantity").asInt()).isEqualTo(7);

        assertThat(typeId(records.get(1))).isEqualTo("productDeleted");
        assertThat(json.readTree(records.get(1).value()).get("skuCode").asText()).isEqualTo(sku);
    }

    @Test
    void rejectedCreateSendsNoEvent() throws Exception {
        String sku = "SKU-" + UUID.randomUUID();
        create(sku, 1);

        // Same SKU again: 409, and the duplicate must not produce a second product-created event.
        String body = """
                {"name": "Phone again", "price": 5, "initialStock": 99, "skuCode": "%s"}
                """.formatted(sku);
        mvc.perform(post("/api/products").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());

        List<ConsumerRecord<String, String>> records = recordsFor(sku, 2, Duration.ofSeconds(10));
        assertThat(records).hasSize(1);
        assertThat(json.readTree(records.get(0).value()).get("quantity").asInt()).isEqualTo(1);
    }
}
