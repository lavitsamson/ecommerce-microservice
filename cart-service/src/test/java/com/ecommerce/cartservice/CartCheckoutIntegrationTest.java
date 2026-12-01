package com.ecommerce.cartservice;

import com.ecommerce.cartservice.kafka.OrderEventsConsumer;
import com.ecommerce.cartservice.model.Cart;
import com.ecommerce.cartservice.model.CartItem;
import com.ecommerce.cartservice.repository.CartCheckoutRepository;
import com.ecommerce.cartservice.repository.CartRepository;
import com.ecommerce.cartservice.service.CartService;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real MySQL and Kafka: order-service's order-placed events (sent here by hand, as order-service
 * sends them) empty the cart after a checkout, once per order.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
class CartCheckoutIntegrationTest {

    @Autowired
    private CartRepository cartRepository;
    @Autowired
    private CartCheckoutRepository checkoutRepository;
    @Autowired
    private CartService cartService;
    @Autowired
    private KafkaConnectionDetails kafka;
    @Autowired
    private ObjectMapper json;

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

    private String cartFor(Object... skuAndQty) {
        String userId = "user-" + UUID.randomUUID();
        Cart cart = Cart.builder().userId(userId).items(new ArrayList<>()).build();
        for (int i = 0; i < skuAndQty.length; i += 2) {
            cart.getItems().add(CartItem.builder().skuCode((String) skuAndQty[i]).quantity((Integer) skuAndQty[i + 1]).cart(cart).build());
        }
        cartRepository.save(cart);
        return userId;
    }

    private void send(String typeId, String orderNumber, Map<String, Object> payload) throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(OrderEventsConsumer.ORDER_EVENTS, orderNumber,
                json.writeValueAsString(payload));
        record.headers().add("__TypeId__", typeId.getBytes(StandardCharsets.UTF_8));
        producer.send(record).get();
    }

    private void orderPlaced(String orderNumber, String userId, boolean fromCart, Object... skuAndQty) throws Exception {
        List<Map<String, Object>> items = new ArrayList<>();
        for (int i = 0; i < skuAndQty.length; i += 2) {
            items.add(Map.of("skuCode", skuAndQty[i], "quantity", skuAndQty[i + 1]));
        }
        send("orderPlaced", orderNumber, Map.of("orderNumber", orderNumber, "items", items, "userId", userId, "fromCart", fromCart));
    }

    private Map<String, Integer> lines(String userId) {
        return cartService.getCart(userId).items().stream()
                .collect(java.util.stream.Collectors.toMap(i -> i.skuCode(), i -> i.quantity(), (a, b) -> a, java.util.TreeMap::new));
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        Instant deadline = Instant.now().plusSeconds(30);
        while (!condition.getAsBoolean() && Instant.now().isBefore(deadline)) {
            Thread.sleep(100);
        }
        assertThat(condition.getAsBoolean()).as("condition within 30 s").isTrue();
    }

    @Test
    void aCheckoutRemovesTheOrderedItemsOnceAndKeepsTheRest() throws Exception {
        String userId = cartFor("A", 3, "B", 1, "C", 2);
        String orderNumber = "order-" + UUID.randomUUID();

        orderPlaced(orderNumber, userId, true, "A", 2, "B", 1);
        orderPlaced(orderNumber, userId, true, "A", 2, "B", 1); // redelivered
        await(() -> checkoutRepository.existsByOrderNumber(orderNumber));

        // A later message on the same partition (same key) has been handled, so the duplicate before it was too.
        send("orderCancelled", orderNumber, Map.of("orderNumber", orderNumber, "items", List.of()));
        String marker = "order-" + UUID.randomUUID();
        orderPlaced(marker, cartFor("X", 1), true, "X", 1);
        await(() -> checkoutRepository.existsByOrderNumber(marker));

        assertThat(lines(userId)).containsExactlyEntriesOf(new java.util.TreeMap<>(Map.of("A", 1, "C", 2)));
    }

    @Test
    void anOrderPlacedDirectlyLeavesTheCartAlone() throws Exception {
        String userId = cartFor("A", 3);
        String direct = "order-" + UUID.randomUUID();
        orderPlaced(direct, userId, false, "A", 3);

        String marker = "order-" + UUID.randomUUID();
        orderPlaced(marker, cartFor("X", 1), true, "X", 1);
        await(() -> checkoutRepository.existsByOrderNumber(marker));

        assertThat(lines(userId)).containsExactlyEntriesOf(Map.of("A", 3));
        assertThat(checkoutRepository.existsByOrderNumber(direct)).isFalse();
    }
}
