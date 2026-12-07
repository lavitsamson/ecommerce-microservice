package com.ecommerce.notificationservice.config;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.FunctionCounter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class ObservabilityConfigTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();

    ObservabilityConfigTest() {
        registry.config().meterFilter(new ObservabilityConfig().denyKafkaClientCounters());
    }

    @Test
    void dropsKafkaCountersEvenWhenNegative() {
        FunctionCounter.builder("kafka.consumer.coordinator.rebalance.latency.total", this, o -> -840)
                .register(registry);

        assertThat(registry.find("kafka.consumer.coordinator.rebalance.latency.total").meter()).isNull();
    }

    @Test
    void keepsKafkaGaugesAndOtherCounters() {
        Gauge.builder("kafka.consumer.fetch.manager.records.lag.max", () -> 3).register(registry);
        registry.counter("orders.placed").increment();

        assertThat(registry.find("kafka.consumer.fetch.manager.records.lag.max").gauge()).isNotNull();
        assertThat(registry.find("orders.placed").counter()).isNotNull();
    }
}
