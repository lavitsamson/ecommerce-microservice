package com.ecommerce.productservice.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class KafkaTopicConfig {

    /**
     * Product created and deleted share one topic keyed by SKU, so consumers see them for a given
     * SKU in the order they happened.
     */
    public static final String PRODUCT_EVENTS_TOPIC = "product-events";

    @Bean
    public NewTopic productEventsTopic() {
        return TopicBuilder.name(PRODUCT_EVENTS_TOPIC).build();
    }
}
