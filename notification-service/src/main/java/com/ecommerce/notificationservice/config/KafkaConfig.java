package com.ecommerce.notificationservice.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
public class KafkaConfig {

    /**
     * When the mail server is unreachable, a message is retried every {@code retry-interval} for
     * {@code retries} times (a minute by default) before it is logged and skipped. The default would
     * give up after ten immediate attempts, so a mail server restart would lose emails.
     */
    @Bean
    public CommonErrorHandler kafkaErrorHandler(@Value("${notification.retry-interval-ms:5000}") long intervalMs,
                                                @Value("${notification.retries:12}") long retries) {
        return new DefaultErrorHandler(new FixedBackOff(intervalMs, retries));
    }
}
