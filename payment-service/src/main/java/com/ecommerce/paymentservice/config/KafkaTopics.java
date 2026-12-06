package com.ecommerce.paymentservice.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Topics this service consumes and produces; every message is keyed by order number. */
@Configuration
public class KafkaTopics {

    /** Payment requests from order-service. */
    public static final String PAYMENT_REQUESTS = "payment-requests";
    /** Order placed and order cancelled, from order-service. */
    public static final String ORDER_EVENTS = "order-events";
    /** This service's replies. */
    public static final String PAYMENT_RESULTS = "payment-results";

    @Bean
    public NewTopic paymentResultsTopic() {
        return TopicBuilder.name(PAYMENT_RESULTS).build();
    }

    /** Produced by order-service; declared here too so the listener can start first. */
    @Bean
    public NewTopic paymentRequestsTopic() {
        return TopicBuilder.name(PAYMENT_REQUESTS).build();
    }
}
