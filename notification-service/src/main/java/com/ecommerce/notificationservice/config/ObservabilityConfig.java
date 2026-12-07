package com.ecommerce.notificationservice.config;

import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.observation.ObservationPredicate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.server.observation.ServerRequestObservationContext;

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
                && request.getCarrier().getRequestURI().startsWith("/actuator"));
    }

    /**
     * Drops the Kafka client's cumulative metrics (exported as counters) and keeps its gauges
     * (lag, rates, averages). Some of those totals are timed with the wall clock, e.g. the
     * consumer's rebalance-latency-total, so a clock jump can make them negative, and the
     * Prometheus client then rejects the whole scrape with a 500. Nothing on the dashboards uses
     * them.
     */
    @Bean
    public MeterFilter denyKafkaClientCounters() {
        return MeterFilter.deny(id -> id.getType() == Meter.Type.COUNTER && id.getName().startsWith("kafka."));
    }
}
