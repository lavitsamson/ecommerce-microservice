package com.ecommerce.auth_service.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class LoginAttemptServiceTest {

    private static final String KEY = "ann@example.com";

    /** A clock the test can move forward. */
    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    private MutableClock clock;
    private LoginAttemptService service;

    @BeforeEach
    void setUp() {
        clock = new MutableClock();
        service = new LoginAttemptService(3, Duration.ofMinutes(15), clock);
    }

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            service.loginFailed(KEY);
        }
    }

    @Test
    void notLockedBelowTheLimit() {
        fail(2);
        assertThat(service.isLocked(KEY)).isFalse();
    }

    @Test
    void lockedOnceTheLimitIsReached() {
        fail(3);
        assertThat(service.isLocked(KEY)).isTrue();
    }

    @Test
    void lockIsPerAccount() {
        fail(3);
        assertThat(service.isLocked("other@example.com")).isFalse();
    }

    @Test
    void lockExpiresAfterTheLockDuration() {
        fail(3);
        clock.advance(Duration.ofMinutes(15).minusSeconds(1));
        assertThat(service.isLocked(KEY)).isTrue();

        clock.advance(Duration.ofSeconds(1));
        assertThat(service.isLocked(KEY)).isFalse();
    }

    @Test
    void countingRestartsAfterAnExpiredLock() {
        fail(3);
        clock.advance(Duration.ofMinutes(16));

        // One failure after the lock expired is a fresh first failure, not the fourth.
        fail(1);
        assertThat(service.isLocked(KEY)).isFalse();
        fail(2);
        assertThat(service.isLocked(KEY)).isTrue();
    }

    @Test
    void successResetsTheCounter() {
        fail(2);
        service.loginSucceeded(KEY);
        fail(2);
        assertThat(service.isLocked(KEY)).isFalse();
    }
}
