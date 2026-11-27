package com.ecommerce.auth_service.security;

import com.ecommerce.auth_service.model.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

/**
 * Issues and verifies access tokens.
 * Claims: sub = user id, email, role. The gateway relies on these to identify the caller.
 */
@Component
public class JwtService {

    public static final String EMAIL_CLAIM = "email";
    public static final String ROLE_CLAIM = "role";
    private static final int MIN_SECRET_BYTES = 32; // 256 bits, required for HMAC-SHA256

    private final SecretKey key;
    private final Duration validity;

    public JwtService(@Value("${jwt.secret}") String secret,
                      @Value("${jwt.expiration:PT1H}") Duration validity) {
        byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < MIN_SECRET_BYTES) {
            throw new IllegalStateException("jwt.secret (JWT_SECRET) must be at least " + MIN_SECRET_BYTES + " bytes");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
        this.validity = validity;
    }

    public String generateToken(User user) {
        Date now = new Date();
        return Jwts.builder()
                .subject(String.valueOf(user.getId()))
                .claim(EMAIL_CLAIM, user.getEmail())
                .claim(ROLE_CLAIM, user.getRole().name())
                .issuedAt(now)
                .expiration(new Date(now.getTime() + validity.toMillis()))
                .id(UUID.randomUUID().toString())
                .signWith(key)
                .compact();
    }

    /** @return the verified claims, or empty if the token is invalid, expired or tampered with. */
    public Optional<Claims> parse(String token) {
        try {
            return Optional.of(Jwts.parser()
                    .verifyWith(key)
                    .build()
                    .parseSignedClaims(token)
                    .getPayload());
        } catch (JwtException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public long getValiditySeconds() {
        return validity.toSeconds();
    }
}
