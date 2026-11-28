package com.ecommerce.orderservice.config;

import com.ecommerce.orderservice.kafka.OrderProducer;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    @Bean
    public NewTopic orderPlacedTopic() {
        return TopicBuilder.name(OrderProducer.ORDER_PLACED_TOPIC).build();
    }

    /** Produced by inventory-service; declared here too so the listener can start first. */
    @Bean
    public NewTopic stockReservationResultTopic() {
        return TopicBuilder.name(OrderProducer.STOCK_RESERVATION_RESULT_TOPIC).build();
    }
}
