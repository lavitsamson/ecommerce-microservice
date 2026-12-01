package com.ecommerce.cartservice.config;

import com.ecommerce.cartservice.kafka.OrderEventsConsumer;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    /** Produced by order-service; declared here too so the listener can start first. */
    @Bean
    public NewTopic orderEventsTopic() {
        return TopicBuilder.name(OrderEventsConsumer.ORDER_EVENTS).build();
    }
}
