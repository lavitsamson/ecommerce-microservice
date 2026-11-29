package com.ecommerce.orderservice.config;

import com.ecommerce.orderservice.client.ConnectFailureRetryer;
import feign.FeignException;
import feign.Retryer;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.Resilience4JConfigBuilder;
import org.springframework.cloud.client.circuitbreaker.Customizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/**
 * Resilience for the Feign clients. Each client method gets its own circuit breaker
 * ({@code spring.cloud.openfeign.circuitbreaker.enabled}). Timeouts are Feign's connect/read
 * timeouts in application.yml; the Resilience4j time limiter is disabled so that there is only one.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ResilienceConfig.CircuitBreakerProperties.class)
public class ResilienceConfig {

    @ConfigurationProperties("downstream.circuit-breaker")
    public record CircuitBreakerProperties(
            /* Open the circuit when at least this percentage of the recent calls failed ... */
            @DefaultValue("50") float failureRateThreshold,
            /* ... out of the last N calls ... */
            @DefaultValue("10") int slidingWindowSize,
            /* ... but only once this many calls were recorded. */
            @DefaultValue("5") int minimumNumberOfCalls,
            /* How long to fail fast before letting trial calls through again. */
            @DefaultValue("10s") Duration waitDurationInOpenState,
            @DefaultValue("2") int permittedNumberOfCallsInHalfOpenState) {
    }

    @Bean
    Customizer<Resilience4JCircuitBreakerFactory> defaultCircuitBreaker(CircuitBreakerProperties props) {
        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .failureRateThreshold(props.failureRateThreshold())
                .slidingWindowSize(props.slidingWindowSize())
                .minimumNumberOfCalls(props.minimumNumberOfCalls())
                .waitDurationInOpenState(props.waitDurationInOpenState())
                .permittedNumberOfCallsInHalfOpenState(props.permittedNumberOfCallsInHalfOpenState())
                // A 4xx means our request was wrong, not that the other service is unhealthy.
                .ignoreExceptions(FeignException.FeignClientException.class)
                .build();
        return factory -> factory.configureDefault(id -> new Resilience4JConfigBuilder(id)
                .circuitBreakerConfig(config)
                .build());
    }

    /** Used by every Feign client: retries only when the connection could not be opened. */
    @Bean
    Retryer feignRetryer() {
        return new ConnectFailureRetryer();
    }
}
