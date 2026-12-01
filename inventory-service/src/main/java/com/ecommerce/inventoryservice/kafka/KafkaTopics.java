package com.ecommerce.inventoryservice.kafka;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

/** Topics this service consumes and produces. */
@Configuration
public class KafkaTopics {

    public static final String PRODUCT_EVENTS = "product-events";
    /** Order placed and order cancelled, from order-service, keyed by order number. */
    public static final String ORDER_EVENTS = "order-events";
    public static final String STOCK_RESERVATION_RESULT = "stock-reservation-result";

    @Bean
    public NewTopic stockReservationResultTopic() {
        return TopicBuilder.name(STOCK_RESERVATION_RESULT).build();
    }
}
