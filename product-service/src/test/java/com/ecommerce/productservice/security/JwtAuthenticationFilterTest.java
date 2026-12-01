package com.ecommerce.productservice.security;

import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtAuthenticationFilterTest {

    private final JwtAuthenticationFilter filter = new JwtAuthenticationFilter(TestTokens.SECRET, new JsonMapper());

    /** What the controller would see, or null if the filter answered itself. */
    private record Result(MockHttpServletResponse response, HttpServletRequest forwarded) {
    }

    private Result run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Result(response, (HttpServletRequest) chain.getRequest());
    }

    private static MockHttpServletRequest request(String method, String path, String authorization) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, path);
        if (authorization != null) {
            request.addHeader("Authorization", authorization);
        }
        return request;
    }

    private static void assertRejected(Result result, int status) throws Exception {
        assertThat(result.forwarded()).as("request must not reach the controller").isNull();
        assertThat(result.response().getStatus()).isEqualTo(status);
        assertThat(result.response().getContentType()).startsWith("application/problem+json");
        assertThat(result.response().getContentAsString()).contains("\"status\":" + status);
    }

    @Test
    void missingOrMalformedTokenIsRejected() throws Exception {
        assertRejected(run(request("PUT", "/api/products/7", null)), 401);
        assertRejected(run(request("PUT", "/api/products/7", "Basic dXNlcjpwYXNz")), 401);
        assertRejected(run(request("PUT", "/api/products/7", "Bearer not-a-jwt")), 401);
    }

    @Test
    void forgedExpiredOrRolelessTokensAreRejected() throws Exception {
        String otherSecret = "another-secret-that-is-also-32-bytes-long-xyz";
        assertRejected(run(request("PUT", "/api/products/7",
                "Bearer " + TestTokens.token(otherSecret, "42", "CUSTOMER", Duration.ofHours(1)))), 401);
        assertRejected(run(request("PUT", "/api/products/7",
                "Bearer " + TestTokens.token(TestTokens.SECRET, "42", "CUSTOMER", Duration.ofSeconds(-60)))), 401);
        assertRejected(run(request("PUT", "/api/products/7",
                "Bearer " + TestTokens.token(TestTokens.SECRET, "42", null, Duration.ofHours(1)))), 401);
    }

    @Test
    void identityComesFromTheTokenNotFromTheHeaders() throws Exception {
        MockHttpServletRequest request = request("PUT", "/api/products/7", TestTokens.bearer("1", "ADMIN"));
        request.addHeader("X-User-Id", "999");
        request.addHeader("x-user-role", "SPOOFED");

        Result result = run(request);

        HttpServletRequest forwarded = result.forwarded();
        assertThat(forwarded).isNotNull();
        assertThat(forwarded.getHeader("X-User-Id")).isEqualTo("1");
        assertThat(Collections.list(forwarded.getHeaders("X-User-Id"))).containsExactly("1");
        assertThat(forwarded.getHeader("X-User-Role")).isEqualTo("ADMIN");
        assertThat(forwarded.getHeader("X-User-Email")).isEqualTo("user1@example.com");
        assertThat(Collections.list(forwarded.getHeaderNames()))
                .filteredOn(name -> name.equalsIgnoreCase("X-User-Id")).hasSize(1);
        assertThat(forwarded.getHeader("Authorization")).isNotNull(); // other headers untouched
    }

    @Test
    void healthChecksMetricsAndApiDocsNeedNoTokenAndCarryNoIdentity() throws Exception {
        for (String path : new String[]{"/actuator/health", "/actuator/prometheus", "/v3/api-docs"}) {
            MockHttpServletRequest request = request("GET", path, null);
            request.addHeader("X-User-Id", "1");

            Result result = run(request);

            assertThat(result.forwarded()).as(path).isNotNull();
            assertThat(result.forwarded().getHeader("X-User-Id")).isNull();
        }
    }

    @Test
    void corsPreflightIsLetThrough() throws Exception {
        assertThat(run(request("OPTIONS", "/api/products/7", null)).forwarded()).isNotNull();
    }

    @Test
    void readingTheCatalogueIsPublic() throws Exception {
        assertThat(run(request("GET", "/api/products", null)).forwarded()).isNotNull();
        assertThat(run(request("GET", "/api/products/7", null)).forwarded()).isNotNull();
    }

    @Test
    void changesNeedTheAdminRole() throws Exception {
        for (String method : new String[]{"POST", "PUT", "DELETE"}) {
            String path = method.equals("POST") ? "/api/products" : "/api/products/7";
            assertRejected(run(request(method, path, null)), 401);
            assertRejected(run(request(method, path, TestTokens.bearer("42"))), 403);
            assertThat(run(request(method, path, TestTokens.adminBearer())).forwarded()).as(method).isNotNull();
        }
    }

    @Test
    void aShortSecretIsRefusedAtStartup() {
        assertThatThrownBy(() -> new JwtAuthenticationFilter("too-short", new JsonMapper()))
                .isInstanceOf(IllegalStateException.class);
    }
}
