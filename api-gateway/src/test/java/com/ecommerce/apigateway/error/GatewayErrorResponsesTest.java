package com.ecommerce.apigateway.error;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The real gateway (routing, Netty client, timeouts) in front of a stub backend that answers
 * slowly, a port nobody listens on, and a service with no instances. Every error the gateway
 * produces itself must be a problem response without internal details.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.cloud.gateway.server.webflux.httpclient.response-timeout=500ms",
        "spring.cloud.gateway.server.webflux.httpclient.connect-timeout=500"
})
class GatewayErrorResponsesTest {

    private static final HttpServer backend = startBackend();
    private static final int closedPort = freePort();

    @Value("${local.server.port}")
    private int port;

    private WebTestClient client;

    private static HttpServer startBackend() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            s.createContext("/api/products/slow", exchange -> {
                try {
                    Thread.sleep(2_000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                exchange.sendResponseHeaders(200, -1);
                exchange.close();
            });
            s.createContext("/api/products/fail", exchange -> {
                // A service's own error response must pass through untouched.
                byte[] body = "{\"status\":409,\"detail\":\"from the service\"}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
                exchange.sendResponseHeaders(409, body.length);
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

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Replaces the configured routes. All use public paths, so no token is needed. */
    @DynamicPropertySource
    static void routes(DynamicPropertyRegistry registry) {
        String prefix = "spring.cloud.gateway.server.webflux.routes";
        registry.add(prefix + "[0].id", () -> "no-instances");
        registry.add(prefix + "[0].uri", () -> "lb://NO-SUCH-SERVICE");
        registry.add(prefix + "[0].predicates[0]", () -> "Path=/api/products/missing/**");
        registry.add(prefix + "[1].id", () -> "backend");
        registry.add(prefix + "[1].uri", () -> "http://localhost:" + backend.getAddress().getPort());
        registry.add(prefix + "[1].predicates[0]", () -> "Path=/api/products/**");
        registry.add(prefix + "[2].id", () -> "closed-port");
        registry.add(prefix + "[2].uri", () -> "http://localhost:" + closedPort);
        registry.add(prefix + "[2].predicates[0]", () -> "Path=/api/users/**");
    }

    @AfterAll
    static void stopBackend() {
        backend.stop(0);
    }

    @BeforeEach
    void client() {
        client = WebTestClient.bindToServer()
                .baseUrl("http://localhost:" + port)
                .responseTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Test
    void slowServiceIsAGatewayTimeoutProblem() {
        long start = System.nanoTime();
        client.get().uri("/api/products/slow").exchange()
                .expectStatus().isEqualTo(504)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.type").isEqualTo("about:blank")
                .jsonPath("$.title").isEqualTo("Gateway Timeout")
                .jsonPath("$.status").isEqualTo(504)
                .jsonPath("$.detail").isEqualTo(ProblemJsonErrorHandler.TIMEOUT)
                .jsonPath("$.instance").isEqualTo("/api/products/slow");
        long elapsedMillis = (System.nanoTime() - start) / 1_000_000;
        assertThat(elapsedMillis).isLessThan(1_800);
    }

    @Test
    void serviceWithoutInstancesIsAServiceUnavailableProblem() {
        client.get().uri("/api/products/missing/1").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.detail").isEqualTo(ProblemJsonErrorHandler.UNAVAILABLE);
    }

    @Test
    void refusedConnectionIsAServiceUnavailableProblemWithoutInternals() {
        client.post().uri("/api/users/login").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.detail").isEqualTo(ProblemJsonErrorHandler.UNAVAILABLE)
                .jsonPath("$.trace").doesNotExist()
                .jsonPath("$.message").doesNotExist();
    }

    @Test
    void unknownPathIsANotFoundProblem() {
        client.get().uri("/no/such/path").exchange()
                .expectStatus().isNotFound()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody()
                .jsonPath("$.status").isEqualTo(404)
                .jsonPath("$.title").isEqualTo("Not Found")
                .jsonPath("$.instance").isEqualTo("/no/such/path");
    }

    @Test
    void serviceErrorsPassThroughUnchanged() {
        client.get().uri("/api/products/fail").exchange()
                .expectStatus().isEqualTo(409)
                .expectBody()
                .jsonPath("$.detail").isEqualTo("from the service");
    }
}
