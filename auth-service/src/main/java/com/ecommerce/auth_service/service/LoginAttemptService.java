package com.ecommerce.auth_service.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Brute-force protection: after {@code maxAttempts} consecutive failed logins for an account,
 * further attempts are refused for {@code lockDuration}.
 * <p>
 * In-memory and per instance. With several auth-service instances, move this to a shared
 * store such as Redis.
 */
@Service
public class LoginAttemptService {

    private record Attempts(int failures, Instant lockedUntil) {
    }

    private final int maxAttempts;
    private final Duration lockDuration;
    private final Clock clock;
    private final ConcurrentHashMap<String, Attempts> attempts = new ConcurrentHashMap<>();

    @Autowired
    public LoginAttemptService(@Value("${app.login.max-attempts:5}") int maxAttempts,
                               @Value("${app.login.lock-duration:PT15M}") Duration lockDuration) {
        this(maxAttempts, lockDuration, Clock.systemUTC());
    }

    LoginAttemptService(int maxAttempts, Duration lockDuration, Clock clock) {
        this.maxAttempts = maxAttempts;
        this.lockDuration = lockDuration;
        this.clock = clock;
    }

    public boolean isLocked(String key) {
        Attempts a = attempts.get(key);
        return a != null && a.lockedUntil() != null && clock.instant().isBefore(a.lockedUntil());
    }

    public void loginFailed(String key) {
        Instant now = clock.instant();
        attempts.compute(key, (k, a) -> {
            boolean lockExpired = a != null && a.lockedUntil() != null && !now.isBefore(a.lockedUntil());
            int failures = (a == null || lockExpired) ? 1 : a.failures() + 1;
            Instant lockedUntil = failures >= maxAttempts ? now.plus(lockDuration) : null;
            return new Attempts(failures, lockedUntil);
        });
    }

    public void loginSucceeded(String key) {
        attempts.remove(key);
    }
}
