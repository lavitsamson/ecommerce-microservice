package com.ecommerce.apigateway.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.concurrent.atomic.AtomicReference;

import static com.ecommerce.apigateway.security.JwtAuthenticationFilter.USER_EMAIL_HEADER;
import static com.ecommerce.apigateway.security.JwtAuthenticationFilter.USER_ID_HEADER;
import static com.ecommerce.apigateway.security.JwtAuthenticationFilter.USER_ROLE_HEADER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtAuthenticationFilterTest {

    private static final String SECRET = "test-secret-that-is-at-least-32-bytes-long-0123456789";
    private static final String OTHER_SECRET = "another-secret-that-is-also-32-bytes-long-9876543210";

    private JwtAuthenticationFilter filter;
    /** The request the chain received, or null if the filter rejected it. */
    private AtomicReference<ServerWebExchange> forwarded;
    private GatewayFilterChain chain;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthenticationFilter(new JwtValidator(SECRET));
        forwarded = new AtomicReference<>();
        chain = exchange -> {
            forwarded.set(exchange);
            return Mono.empty();
        };
    }

    // ---- helpers -------------------------------------------------------------------------------

    private static String token(String secret, String subject, String role, Instant expiresAt) {
        var builder = Jwts.builder()
                .subject(subject)
                .claim("email", "user@example.com")
                .issuedAt(new Date())
                .expiration(Date.from(expiresAt))
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)));
        if (role != null) {
            builder.claim("role", role);
        }
        return builder.compact();
    }

    private static String validToken(String role) {
        return token(SECRET, "42", role, Instant.now().plusSeconds(3600));
    }

    private MockServerWebExchange run(MockServerHttpRequest request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        StepVerifier.create(filter.filter(exchange, chain)).verifyComplete();
        return exchange;
    }

    private static MockServerHttpRequest.BaseBuilder<?> withToken(MockServerHttpRequest.BaseBuilder<?> builder,
                                                                   String token) {
        return builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private void assertRejected(MockServerWebExchange exchange, HttpStatus status) {
        assertThat(forwarded.get()).as("request must not reach the downstream service").isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(status);
        assertThat(exchange.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("\"type\":\"about:blank\"", "\"title\":\"" + status.getReasonPhrase() + "\"",
                        "\"status\":" + status.value(), "\"detail\":", "\"instance\":\"" + exchange.getRequest().getPath().value() + "\"");
    }

    private HttpHeaders forwardedHeaders() {
        assertThat(forwarded.get()).as("request should reach the downstream service").isNotNull();
        return forwarded.get().getRequest().getHeaders();
    }

    // ---- tests ---------------------------------------------------------------------------------

    @Nested
    class PublicEndpoints {

        @Test
        void registerAndLoginNeedNoToken() {
            run(MockServerHttpRequest.post("/api/users/register").build());
            assertThat(forwarded.get()).isNotNull();

            forwarded.set(null);
            run(MockServerHttpRequest.post("/api/users/login").build());
            assertThat(forwarded.get()).isNotNull();
        }

        @Test
        void productReadsNeedNoToken() {
            run(MockServerHttpRequest.get("/api/products").build());
            assertThat(forwarded.get()).isNotNull();

            forwarded.set(null);
            run(MockServerHttpRequest.get("/api/products/7").build());
            assertThat(forwarded.get()).isNotNull();
        }

        @Test
        void apiDescriptionsNeedNoTokenButOnlyForReading() {
            run(MockServerHttpRequest.get("/api-docs/order-service").build());
            assertThat(forwarded.get()).isNotNull();

            forwarded.set(null);
            assertRejected(run(MockServerHttpRequest.post("/api-docs/order-service").build()), HttpStatus.UNAUTHORIZED);
            assertRejected(run(MockServerHttpRequest.get("/api-docs/order-service/more").build()), HttpStatus.UNAUTHORIZED);
        }

        @Test
        void corsPreflightIsLetThrough() {
            run(MockServerHttpRequest.options("/api/cart").build());
            assertThat(forwarded.get()).isNotNull();
        }

        @Test
        void spoofedIdentityHeadersAreStripped() {
            run(MockServerHttpRequest.get("/api/products")
                    .header(USER_ID_HEADER, "1")
                    .header(USER_ROLE_HEADER, "ADMIN")
                    .header(USER_EMAIL_HEADER, "admin@example.com")
                    .build());

            HttpHeaders headers = forwardedHeaders();
            assertThat(headers.containsHeader(USER_ID_HEADER)).isFalse();
            assertThat(headers.containsHeader(USER_ROLE_HEADER)).isFalse();
            assertThat(headers.containsHeader(USER_EMAIL_HEADER)).isFalse();
        }

        @Test
        void otherMethodsOnPublicPathsAreNotPublic() {
            // GET /api/users/me and POST /api/products are not on the public list.
            assertRejected(run(MockServerHttpRequest.get("/api/users/me").build()), HttpStatus.UNAUTHORIZED);
        }
    }

    @Nested
    class Authentication {

        @Test
        void missingTokenIsRejected() {
            assertRejected(run(MockServerHttpRequest.get("/api/cart").build()), HttpStatus.UNAUTHORIZED);
        }

        @Test
        void nonBearerSchemeIsRejected() {
            var request = MockServerHttpRequest.get("/api/cart")
                    .header(HttpHeaders.AUTHORIZATION, "Basic dXNlcjpwYXNz").build();
            assertRejected(run(request), HttpStatus.UNAUTHORIZED);
        }

        @Test
        void garbageTokenIsRejected() {
            assertRejected(run(withToken(MockServerHttpRequest.get("/api/cart"), "not-a-jwt").build()),
                    HttpStatus.UNAUTHORIZED);
        }

        @Test
        void emptyTokenIsRejected() {
            assertRejected(run(withToken(MockServerHttpRequest.get("/api/cart"), "").build()),
                    HttpStatus.UNAUTHORIZED);
        }

        @Test
        void expiredTokenIsRejected() {
            String expired = token(SECRET, "42", "CUSTOMER", Instant.now().minusSeconds(60));
            assertRejected(run(withToken(MockServerHttpRequest.get("/api/cart"), expired).build()),
                    HttpStatus.UNAUTHORIZED);
        }

        @Test
        void tokenSignedWithAnotherKeyIsRejected() {
            String forged = token(OTHER_SECRET, "42", "ADMIN", Instant.now().plusSeconds(3600));
            assertRejected(run(withToken(MockServerHttpRequest.get("/api/cart"), forged).build()),
                    HttpStatus.UNAUTHORIZED);
        }

        @Test
        void unsignedTokenIsRejected() {
            String unsigned = Jwts.builder().subject("42").claim("role", "ADMIN")
                    .expiration(Date.from(Instant.now().plusSeconds(3600))).compact();
            assertRejected(run(withToken(MockServerHttpRequest.get("/api/cart"), unsigned).build()),
                    HttpStatus.UNAUTHORIZED);
        }

        @Test
        void tokenWithoutRoleIsRejected() {
            String noRole = token(SECRET, "42", null, Instant.now().plusSeconds(3600));
            assertRejected(run(withToken(MockServerHttpRequest.get("/api/cart"), noRole).build()),
                    HttpStatus.UNAUTHORIZED);
        }

        @Test
        void validTokenForwardsIdentityFromTheTokenNotTheClient() {
            var request = withToken(MockServerHttpRequest.get("/api/cart"), validToken("CUSTOMER"))
                    .header(USER_ID_HEADER, "1")
                    .header(USER_ROLE_HEADER, "ADMIN")
                    .build();
            run(request);

            HttpHeaders headers = forwardedHeaders();
            assertThat(headers.get(USER_ID_HEADER)).containsExactly("42");
            assertThat(headers.get(USER_ROLE_HEADER)).containsExactly("CUSTOMER");
            assertThat(headers.get(USER_EMAIL_HEADER)).containsExactly("user@example.com");
        }
    }

    @Nested
    class Authorization {

        @ParameterizedTest
        @ValueSource(strings = {"/api/products", "/api/products/7", "/api/inventory", "/api/inventory/7"})
        void customerCannotWriteCatalogOrStock(String path) {
            var request = withToken(MockServerHttpRequest.method(HttpMethod.POST, path), validToken("CUSTOMER")).build();
            assertRejected(run(request), HttpStatus.FORBIDDEN);
        }

        @ParameterizedTest
        @ValueSource(strings = {"POST", "PUT", "PATCH", "DELETE"})
        void adminCanWriteCatalog(String method) {
            var request = withToken(MockServerHttpRequest.method(HttpMethod.valueOf(method), "/api/products/7"),
                    validToken("ADMIN")).build();
            run(request);
            assertThat(forwardedHeaders().get(USER_ROLE_HEADER)).containsExactly("ADMIN");
        }

        @Test
        void customerCanReadInventory() {
            run(withToken(MockServerHttpRequest.get("/api/inventory/7"), validToken("CUSTOMER")).build());
            assertThat(forwarded.get()).isNotNull();
        }

        @Test
        void customerCanUseCartAndOrders() {
            run(withToken(MockServerHttpRequest.post("/api/cart/add"), validToken("CUSTOMER")).build());
            assertThat(forwarded.get()).isNotNull();

            forwarded.set(null);
            run(withToken(MockServerHttpRequest.post("/api/order/place"), validToken("CUSTOMER")).build());
            assertThat(forwarded.get()).isNotNull();
        }
    }

    @Nested
    class PathTricks {

        @ParameterizedTest
        @ValueSource(strings = {
                "/api/products/../cart",
                "/api/products/%2e%2e/cart",
                "/api/products/%2E%2E/cart",
                "/api/products%2fcart",
                "/api/products%5ccart"
        })
        void traversalAndEncodedSeparatorsAreRejectedBeforeMatching(String path) {
            // URI.create keeps the path exactly as sent (the String overloads would re-encode the '%').
            var request = MockServerHttpRequest.method(HttpMethod.GET, URI.create(path)).build();
            assertRejected(run(request), HttpStatus.BAD_REQUEST);
        }
    }

    @Test
    void shortSecretIsRefusedAtStartup() {
        assertThatThrownBy(() -> new JwtValidator("too-short"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("at least 32 bytes");
    }
}
