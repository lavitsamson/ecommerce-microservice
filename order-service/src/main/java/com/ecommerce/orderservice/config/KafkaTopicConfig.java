package com.ecommerce.orderservice.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    /** Order placed and order cancelled, keyed by order number so both stay in order per order. */
    public static final String ORDER_EVENTS_TOPIC = "order-events";
    /** inventory-service's replies to order-placed. */
    public static final String STOCK_RESERVATION_RESULT_TOPIC = "stock-reservation-result";

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(ORDER_EVENTS_TOPIC).build();
    }

    /** Produced by inventory-service; declared here too so the listener can start first. */
    @Bean
    public NewTopic stockReservationResultTopic() {
        return TopicBuilder.name(STOCK_RESERVATION_RESULT_TOPIC).build();
    }
}
