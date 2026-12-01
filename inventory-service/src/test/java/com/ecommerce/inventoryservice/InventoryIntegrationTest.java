package com.ecommerce.inventoryservice;

import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.kafka.KafkaTopics;
import com.ecommerce.inventoryservice.model.Inventory;
import com.ecommerce.inventoryservice.model.StockReservation;
import com.ecommerce.inventoryservice.repository.InventoryRepository;
import com.ecommerce.inventoryservice.repository.StockReservationRepository;
import com.ecommerce.inventoryservice.service.InventoryService;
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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real MySQL and Kafka (Testcontainers): row locking under concurrent orders, idempotent redelivery,
 * and the saga messages exchanged with product-service and order-service.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class InventoryIntegrationTest {

    @Autowired
    private InventoryService inventoryService;
    @Autowired
    private InventoryRepository inventoryRepository;
    @Autowired
    private StockReservationRepository reservationRepository;
    @Autowired
    private KafkaConnectionDetails kafka;
    @Autowired
    private ObjectMapper json;

    private KafkaProducer<String, String> producer;
    private KafkaConsumer<String, String> replies;

    @BeforeEach
    void connect() {
        String servers = String.join(",", kafka.getBootstrapServers());
        producer = new KafkaProducer<>(Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, servers),
                new StringSerializer(), new StringSerializer());
        replies = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, servers,
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"
        ), new StringDeserializer(), new StringDeserializer());
        replies.subscribe(List.of(KafkaTopics.STOCK_RESERVATION_RESULT));
    }

    @AfterEach
    void disconnect() {
        producer.close();
        replies.close();
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static String unique(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private String stockRow(int quantity) {
        String sku = unique("SKU");
        inventoryRepository.save(Inventory.builder().skuCode(sku).quantity(quantity).build());
        return sku;
    }

    private int stockOf(String sku) {
        return inventoryRepository.findBySkuCode(sku).orElseThrow().getQuantity();
    }

    /** Sends a message the way the other services do: JSON body plus a logical type id header. */
    private void send(String topic, String key, String typeId, Object payload) throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, json.writeValueAsString(payload));
        record.headers().add("__TypeId__", typeId.getBytes(StandardCharsets.UTF_8));
        producer.send(record).get();
    }

    private List<ConsumerRecord<String, String>> repliesFor(String orderNumber, int expected) {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        Instant deadline = Instant.now().plusSeconds(30);
        while (Instant.now().isBefore(deadline) && found.size() < expected) {
            replies.poll(Duration.ofMillis(250)).forEach(r -> {
                if (orderNumber.equals(r.key())) {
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

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("Condition not met within 30 s");
            }
            Thread.sleep(200);
        }
    }

    // ---- tests ---------------------------------------------------------------------------------

    @Test
    void concurrentOrdersNeverOversell() throws Exception {
        String sku = stockRow(3);
        int orders = 10;
        ExecutorService pool = Executors.newFixedThreadPool(orders);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<?>> results = new ArrayList<>();
            for (int i = 0; i < orders; i++) {
                String orderNumber = unique("race");
                Callable<Void> task = () -> {
                    start.await();
                    inventoryService.reserve(new OrderPlacedEvent(orderNumber,
                            List.of(new OrderPlacedEvent.Item(sku, 1))));
                    return null;
                };
                results.add(pool.submit(task));
            }
            start.countDown();
            for (Future<?> f : results) {
                f.get(); // rethrows anything that failed inside reserve()
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(stockOf(sku)).isZero();
        long reserved = reservationRepository.findAll().stream()
                .filter(r -> r.getOrderNumber().startsWith("race-"))
                .filter(r -> r.getStatus() == StockReservation.Status.RESERVED)
                .count();
        assertThat(reserved).isEqualTo(3);
    }

    @Test
    void orderPlacedMessageIsReservedAndAnswered() throws Exception {
        String sku = stockRow(5);
        String orderNumber = unique("order");

        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderPlaced",
                Map.of("orderNumber", orderNumber, "items", List.of(Map.of("skuCode", sku, "quantity", 2))));

        List<ConsumerRecord<String, String>> answer = repliesFor(orderNumber, 1);
        assertThat(answer).hasSize(1);
        assertThat(typeId(answer.get(0))).isEqualTo("stockReserved");
        assertThat(json.readTree(answer.get(0).value()).get("orderNumber").asText()).isEqualTo(orderNumber);
        assertThat(stockOf(sku)).isEqualTo(3);
    }

    @Test
    void insufficientStockIsAnsweredWithARejection() throws Exception {
        String sku = stockRow(1);
        String orderNumber = unique("order");

        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderPlaced",
                Map.of("orderNumber", orderNumber, "items", List.of(Map.of("skuCode", sku, "quantity", 2))));

        List<ConsumerRecord<String, String>> answer = repliesFor(orderNumber, 1);
        assertThat(answer).hasSize(1);
        assertThat(typeId(answer.get(0))).isEqualTo("stockRejected");
        assertThat(json.readTree(answer.get(0).value()).get("reason").asText()).isEqualTo("Insufficient stock for " + sku);
        assertThat(stockOf(sku)).isEqualTo(1);
    }

    @Test
    void redeliveredOrderIsDeductedOnceAndAnsweredTwice() throws Exception {
        String sku = stockRow(5);
        String orderNumber = unique("order");
        Map<String, Object> event = Map.of("orderNumber", orderNumber,
                "items", List.of(Map.of("skuCode", sku, "quantity", 2)));

        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderPlaced", event);
        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderPlaced", event);

        List<ConsumerRecord<String, String>> answers = repliesFor(orderNumber, 2);
        assertThat(answers).extracting(InventoryIntegrationTest::typeId).containsExactly("stockReserved", "stockReserved");
        assertThat(stockOf(sku)).isEqualTo(3);
    }

    @Test
    void cancelledOrderGetsItsStockBackExactlyOnce() throws Exception {
        String sku = stockRow(5);
        String orderNumber = unique("order");
        Map<String, Object> lines = Map.of("orderNumber", orderNumber,
                "items", List.of(Map.of("skuCode", sku, "quantity", 2)));

        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderPlaced", lines);
        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderCancelled", lines);
        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderCancelled", lines); // redelivery

        await(() -> reservationRepository.findByOrderNumber(orderNumber)
                .map(r -> r.getStatus() == StockReservation.Status.RELEASED).orElse(false));
        assertThat(repliesFor(orderNumber, 1)).extracting(InventoryIntegrationTest::typeId).containsExactly("stockReserved");

        // A later message on the topic has been handled, so the duplicate cancellation before it was too.
        String marker = unique("order");
        send(KafkaTopics.ORDER_EVENTS, marker, "orderPlaced",
                Map.of("orderNumber", marker, "items", List.of(Map.of("skuCode", sku, "quantity", 1))));
        repliesFor(marker, 1);

        assertThat(stockOf(sku)).isEqualTo(4); // 5 - 2 + 2 - 1
    }

    @Test
    void malformedMessageDoesNotBlockThePartition() throws Exception {
        String orderNumber = unique("order");
        String sku = stockRow(5);

        // Not valid JSON for the declared type: must be skipped, not retried forever.
        ProducerRecord<String, String> poison = new ProducerRecord<>(KafkaTopics.ORDER_EVENTS, orderNumber, "{not json");
        poison.headers().add("__TypeId__", "orderPlaced".getBytes(StandardCharsets.UTF_8));
        producer.send(poison).get();

        send(KafkaTopics.ORDER_EVENTS, orderNumber, "orderPlaced",
                Map.of("orderNumber", orderNumber, "items", List.of(Map.of("skuCode", sku, "quantity", 1))));

        assertThat(repliesFor(orderNumber, 1)).extracting(InventoryIntegrationTest::typeId).containsExactly("stockReserved");
    }

    @Test
    void productEventsCreateAndRemoveTheStockRow() throws Exception {
        String sku = unique("SKU");

        send(KafkaTopics.PRODUCT_EVENTS, sku, "productCreated", Map.of("skuCode", sku, "quantity", 8));
        await(() -> inventoryRepository.findBySkuCode(sku).isPresent());
        assertThat(stockOf(sku)).isEqualTo(8);

        // A redelivered create must not reset stock that has changed since.
        inventoryService.setQuantity(sku, 2);
        send(KafkaTopics.PRODUCT_EVENTS, sku, "productCreated", Map.of("skuCode", sku, "quantity", 8));
        send(KafkaTopics.PRODUCT_EVENTS, sku, "productDeleted", Map.of("skuCode", sku));
        await(() -> inventoryRepository.findBySkuCode(sku).isEmpty());
    }
}
