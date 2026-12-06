package com.ecommerce.notificationservice.kafka;

import com.ecommerce.notificationservice.event.OrderStatusChangedEvent;
import com.ecommerce.notificationservice.service.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class OrderStatusConsumer {

    static final String ORDER_STATUS_TOPIC = "order-status";

    private final NotificationService notificationService;

    @KafkaListener(topics = ORDER_STATUS_TOPIC, groupId = "notification-group")
    public void onStatusChanged(OrderStatusChangedEvent event) {
        notificationService.notify(event);
    }
}
