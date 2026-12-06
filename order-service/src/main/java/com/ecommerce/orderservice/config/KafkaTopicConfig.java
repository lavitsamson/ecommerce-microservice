package com.ecommerce.orderservice.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Every message is keyed by order number, so the messages about one order stay in order on a topic. */
@Configuration
public class KafkaTopicConfig {

    /** Order placed and order cancelled (inventory-service, cart-service, payment-service). */
    public static final String ORDER_EVENTS_TOPIC = "order-events";
    /** inventory-service's replies to order-placed. */
    public static final String STOCK_RESERVATION_RESULT_TOPIC = "stock-reservation-result";
    /** Payment requests to payment-service, once the stock is reserved. */
    public static final String PAYMENT_REQUESTS_TOPIC = "payment-requests";
    /** payment-service's replies to payment requests. */
    public static final String PAYMENT_RESULTS_TOPIC = "payment-results";
    /** An order reached CONFIRMED or CANCELLED (notification-service). */
    public static final String ORDER_STATUS_TOPIC = "order-status";

    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(ORDER_EVENTS_TOPIC).build();
    }

    @Bean
    public NewTopic paymentRequestsTopic() {
        return TopicBuilder.name(PAYMENT_REQUESTS_TOPIC).build();
    }

    @Bean
    public NewTopic orderStatusTopic() {
        return TopicBuilder.name(ORDER_STATUS_TOPIC).build();
    }

    /** Produced by inventory-service; declared here too so the listener can start first. */
    @Bean
    public NewTopic stockReservationResultTopic() {
        return TopicBuilder.name(STOCK_RESERVATION_RESULT_TOPIC).build();
    }

    /** Produced by payment-service; declared here too so the listener can start first. */
    @Bean
    public NewTopic paymentResultsTopic() {
        return TopicBuilder.name(PAYMENT_RESULTS_TOPIC).build();
    }
}
