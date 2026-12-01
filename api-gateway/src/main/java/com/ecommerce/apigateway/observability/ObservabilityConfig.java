package com.ecommerce.apigateway.observability;

import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.reactive.observation.ServerRequestObservationContext;

/** Tracing and metrics settings beyond application.yml. */
@Configuration
public class ObservabilityConfig {

    /**
     * No traces or request metrics for actuator calls: Docker health checks and Prometheus scrapes
     * every few seconds would bury the real requests in Zipkin.
     */
    @Bean
    public ObservationPredicate skipActuatorRequests() {
        return (name, context) -> !(context instanceof ServerRequestObservationContext request
                && request.getCarrier().getPath().value().startsWith("/actuator"));
    }
}
