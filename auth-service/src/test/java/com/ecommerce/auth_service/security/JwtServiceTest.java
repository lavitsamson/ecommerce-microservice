package com.ecommerce.auth_service.security;

import com.ecommerce.auth_service.model.Role;
import com.ecommerce.auth_service.model.User;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JwtServiceTest {

    private static final String SECRET = "test-secret-that-is-at-least-32-bytes-long-0123456789";

    private final JwtService jwtService = new JwtService(SECRET, Duration.ofHours(1));
    private final User user = User.builder().id(42L).name("Ann").email("ann@example.com").role(Role.ADMIN).build();

    @Test
    void tokenCarriesIdEmailAndRole() {
        Claims claims = jwtService.parse(jwtService.generateToken(user)).orElseThrow();

        assertThat(claims.getSubject()).isEqualTo("42");
        assertThat(claims.get(JwtService.EMAIL_CLAIM, String.class)).isEqualTo("ann@example.com");
        assertThat(claims.get(JwtService.ROLE_CLAIM, String.class)).isEqualTo("ADMIN");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.getExpiration().getTime() - claims.getIssuedAt().getTime())
                .isEqualTo(Duration.ofHours(1).toMillis());
    }

    @Test
    void everyTokenHasItsOwnId() {
        String first = jwtService.generateToken(user);
        String second = jwtService.generateToken(user);
        assertThat(jwtService.parse(first).orElseThrow().getId())
                .isNotEqualTo(jwtService.parse(second).orElseThrow().getId());
    }

    @Test
    void tokenFromAnotherKeyIsRejected() {
        JwtService other = new JwtService("another-secret-that-is-also-32-bytes-long-9876543210", Duration.ofHours(1));
        assertThat(jwtService.parse(other.generateToken(user))).isEmpty();
    }

    @Test
    void expiredTokenIsRejected() {
        JwtService alreadyExpired = new JwtService(SECRET, Duration.ofSeconds(-1));
        assertThat(jwtService.parse(alreadyExpired.generateToken(user))).isEmpty();
    }

    @Test
    void tamperedTokenIsRejected() {
        String token = jwtService.generateToken(user);
        String[] parts = token.split("\\.");
        // Flip one character of the payload: the signature no longer matches.
        char c = parts[1].charAt(5);
        parts[1] = parts[1].substring(0, 5) + (c == 'A' ? 'B' : 'A') + parts[1].substring(6);
        assertThat(jwtService.parse(String.join(".", parts))).isEmpty();
    }

    @Test
    void garbageAndEmptyTokensAreRejected() {
        assertThat(jwtService.parse("not-a-jwt")).isEmpty();
        assertThat(jwtService.parse("")).isEmpty();
    }

    @Test
    void validityIsReportedInSeconds() {
        assertThat(jwtService.getValiditySeconds()).isEqualTo(3600);
    }

    @Test
    void shortSecretIsRefused() {
        assertThatThrownBy(() -> new JwtService("too-short", Duration.ofHours(1)))
                .isInstanceOf(IllegalStateException.class);
    }
}
