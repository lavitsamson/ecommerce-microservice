package com.ecommerce.cartservice.client;

import com.ecommerce.cartservice.TestcontainersConfiguration;
import com.ecommerce.cartservice.dto.ProductPriceResponse;
import com.ecommerce.cartservice.exception.ServiceUnavailableException;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The real Feign client, circuit breaker and fallback against a stub product-service
 * (a local HTTP server registered through the simple discovery client).
 */
@SpringBootTest(properties = {
        "spring.cloud.openfeign.client.config.default.read-timeout=500",
        "downstream.circuit-breaker.wait-duration-in-open-state=1h"
})
@Import(TestcontainersConfiguration.class)
class ProductClientResilienceTest {

    enum Behaviour { OK, SERVER_ERROR, BAD_REQUEST, SLOW }

    private static final AtomicInteger hits = new AtomicInteger();
    private static volatile Behaviour behaviour = Behaviour.OK;
    private static volatile String lastQuery;
    private static final HttpServer server = startStub();

    @Autowired
    private ProductServiceClient client;

    @Autowired
    private Resilience4JCircuitBreakerFactory circuitBreakers;

    private static HttpServer startStub() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext("/api/products/validate", exchange -> {
                hits.incrementAndGet();
                int status = switch (behaviour) {
                    case OK, SLOW -> 200;
                    case SERVER_ERROR -> 500;
                    case BAD_REQUEST -> 400;
                };
                if (behaviour == Behaviour.SLOW) {
                    try {
                        Thread.sleep(2_000);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                byte[] body = "true".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            s.createContext("/api/products/prices", exchange -> {
                hits.incrementAndGet();
                lastQuery = exchange.getRequestURI().getQuery();
                int status = behaviour == Behaviour.SERVER_ERROR ? 500 : 200;
                byte[] body = "[{\"skuCode\":\"SKU-1\",\"price\":9.99}]".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, body.length);
                exchange.getResponseBody().write(body);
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
    static void productService(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.discovery.client.simple.instances.product-service[0].uri",
                () -> "http://localhost:" + server.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        server.stop(0);
    }

    @BeforeEach
    void reset() {
        circuitBreakers.getCircuitBreakerRegistry().getAllCircuitBreakers().forEach(CircuitBreaker::reset);
        behaviour = Behaviour.OK;
        hits.set(0);
    }

    @Test
    void healthyCallPassesThrough() {
        assertThat(client.isProductValid("SKU-1")).isTrue();
        assertThat(hits).hasValue(1);
    }

    @Test
    void batchLookupSendsEverySkuInOneCall() {
        assertThat(client.getPrices(List.of("SKU-1", "SKU-2")))
                .containsExactly(new ProductPriceResponse("SKU-1", new BigDecimal("9.99")));
        assertThat(lastQuery).isEqualTo("skuCode=SKU-1&skuCode=SKU-2");
        assertThat(hits).hasValue(1);
    }

    @Test
    void failedBatchLookupFallsBackToServiceUnavailable() {
        behaviour = Behaviour.SERVER_ERROR;
        assertThatThrownBy(() -> client.getPrices(List.of("SKU-1")))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasCauseInstanceOf(FeignException.InternalServerError.class);
    }

    @Test
    void slowResponseIsCutOffByTheReadTimeout() {
        behaviour = Behaviour.SLOW;
        long start = System.nanoTime();

        assertThatThrownBy(() -> client.isProductValid("SKU-1")).isInstanceOf(ServiceUnavailableException.class);

        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        assertThat(elapsedMillis).isLessThan(1_500);
        assertThat(hits).as("a read timeout is not retried").hasValue(1);
    }

    @Test
    void repeatedServerErrorsOpenTheCircuitAndLaterCallsFailFast() {
        behaviour = Behaviour.SERVER_ERROR;
        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> client.isProductValid("SKU-1"))
                    .isInstanceOf(ServiceUnavailableException.class)
                    .hasCauseInstanceOf(FeignException.InternalServerError.class);
        }
        assertThat(hits).hasValue(5);

        behaviour = Behaviour.OK;
        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> client.isProductValid("SKU-1"))
                    .isInstanceOf(ServiceUnavailableException.class)
                    .hasCauseInstanceOf(CallNotPermittedException.class);
        }
        assertThat(hits).as("an open circuit does not call product-service").hasValue(5);
    }

    @Test
    void clientErrorsAreRethrownAndDoNotOpenTheCircuit() {
        behaviour = Behaviour.BAD_REQUEST;
        for (int i = 0; i < 10; i++) {
            assertThatThrownBy(() -> client.isProductValid("SKU-1")).isInstanceOf(FeignException.BadRequest.class);
        }

        behaviour = Behaviour.OK;
        assertThat(client.isProductValid("SKU-1")).isTrue();
        assertThat(hits).hasValue(11);
    }
}
