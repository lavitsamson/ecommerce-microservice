package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.security.TestTokens;
import org.springframework.http.HttpHeaders;
import com.ecommerce.orderservice.TestcontainersConfiguration;
import com.ecommerce.orderservice.repository.OrderRepository;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Placing an order through the real Feign clients and circuit breakers, against stub product- and
 * inventory-services (local HTTP servers registered through the simple discovery client).
 */
@SpringBootTest(properties = "downstream.circuit-breaker.wait-duration-in-open-state=1h")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class DownstreamResilienceTest {

    private static final AtomicInteger productHits = new AtomicInteger();
    private static final AtomicInteger inventoryHits = new AtomicInteger();
    private static volatile boolean inventoryFails;
    private static final HttpServer products = stub("/api/products/prices", productHits,
            () -> 200, "[{\"skuCode\":\"A\",\"price\":2.50}]");
    private static final HttpServer inventory = stub("/api/inventory", inventoryHits,
            () -> inventoryFails ? 500 : 200, "[{\"skuCode\":\"A\",\"inStock\":true,\"quantity\":10}]");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private OrderRepository orderRepository;
    @Autowired
    private Resilience4JCircuitBreakerFactory circuitBreakers;

    private static HttpServer stub(String path, AtomicInteger hits, java.util.function.IntSupplier status, String body) {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext(path, (HttpExchange exchange) -> {
                hits.incrementAndGet();
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status.getAsInt(), bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            s.setExecutor(Executors.newCachedThreadPool());
            s.start();
            return s;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @DynamicPropertySource
    static void services(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri",
                () -> "http://localhost:" + products.getAddress().getPort());
        registry.add("spring.cloud.discovery.client.simple.instances.inventory-service[0].uri",
                () -> "http://localhost:" + inventory.getAddress().getPort());
    }

    @AfterAll
    static void stopStubs() {
        products.stop(0);
        inventory.stop(0);
    }

    @BeforeEach
    void reset() {
        circuitBreakers.getCircuitBreakerRegistry().getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        inventoryFails = false;
        productHits.set(0);
        inventoryHits.set(0);
    }

    private ResultActions placeOrder() throws Exception {
        return mvc.perform(post("/api/order").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("resilience-user"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"orderLineItemsDtoList\": [{\"skuCode\": \"A\", \"quantity\": 1}]}"));
    }

    @Test
    void ordersGoThroughWhenBothServicesAreHealthy() throws Exception {
        placeOrder().andExpect(status().isCreated());

        assertThat(productHits).hasValue(1);
        assertThat(inventoryHits).hasValue(1);
    }

    @Test
    void failingInventoryOpensOnlyItsOwnCircuit() throws Exception {
        long ordersBefore = orderRepository.count();
        inventoryFails = true;

        for (int i = 0; i < 5; i++) {
            placeOrder().andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.detail").value("A required service is unavailable. Please try again later."));
        }
        assertThat(inventoryHits).hasValue(5);

        // Open now: inventory-service is not called at all, even though it has recovered.
        inventoryFails = false;
        placeOrder().andExpect(status().isServiceUnavailable());
        assertThat(inventoryHits).hasValue(5);

        // product-service has its own circuit, which stayed closed: it was called every time.
        assertThat(productHits).hasValue(6);
        assertThat(orderRepository.count()).as("no order is stored when a check fails").isEqualTo(ordersBefore);
    }
}
