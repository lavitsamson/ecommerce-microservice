package com.ecommerce.orderservice.kafka;

import com.ecommerce.orderservice.config.KafkaTopicConfig;
import com.ecommerce.orderservice.event.StockRejectedEvent;
import com.ecommerce.orderservice.event.StockReservedEvent;
import com.ecommerce.orderservice.service.OrderService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/** Saga step: inventory's reply moves the order on to payment, or cancels it. */
@Component
@RequiredArgsConstructor
@KafkaListener(topics = KafkaTopicConfig.STOCK_RESERVATION_RESULT_TOPIC, groupId = "order-group")
public class StockReservationResultConsumer {

    private final OrderService orderService;

    @KafkaHandler
    public void onReserved(StockReservedEvent event) {
        orderService.stockReserved(event.orderNumber());
    }

    @KafkaHandler
    public void onRejected(StockRejectedEvent event) {
        orderService.stockRejected(event.orderNumber(), event.reason());
    }
}
