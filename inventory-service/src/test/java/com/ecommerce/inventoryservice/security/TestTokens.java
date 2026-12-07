package com.ecommerce.inventoryservice.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;

/** Tokens like auth-service issues them, signed with the test secret (JWT_SECRET in the test application.yml). */
public final class TestTokens {

    public static final String SECRET = "test-secret-that-is-at-least-32-bytes-long-0123456789";

    private TestTokens() {
    }

    /** {@code Authorization} header value for a customer. */
    public static String bearer(String userId) {
        return bearer(userId, "CUSTOMER");
    }

    public static String bearer(String userId, String role) {
        return "Bearer " + token(SECRET, userId, role, Duration.ofHours(1));
    }

    public static String adminBearer() {
        return bearer("1", "ADMIN");
    }

    static String token(String secret, String userId, String role, Duration validFor) {
        Date now = new Date();
        var builder = Jwts.builder()
                .subject(userId)
                .claim("email", "user" + userId + "@example.com")
                .issuedAt(now)
                .expiration(new Date(now.getTime() + validFor.toMillis()))
                .signWith(Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8)));
        if (role != null) {
            builder.claim("role", role);
        }
        return builder.compact();
    }
}
