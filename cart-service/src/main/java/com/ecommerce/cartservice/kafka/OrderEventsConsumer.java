package com.ecommerce.cartservice.kafka;

import com.ecommerce.cartservice.event.OrderCancelledEvent;
import com.ecommerce.cartservice.event.OrderPlacedEvent;
import com.ecommerce.cartservice.service.CartService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaHandler;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Empties the cart after a checkout: order-service places the order and says in its order-placed
 * event that it came from the cart. Orders placed directly, and cancellations, change nothing.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@KafkaListener(topics = OrderEventsConsumer.ORDER_EVENTS, groupId = "cart-group")
public class OrderEventsConsumer {

    public static final String ORDER_EVENTS = "order-events";

    private final CartService cartService;

    @KafkaHandler
    public void onPlaced(OrderPlacedEvent event) {
        if (!event.fromCart()) {
            return;
        }
        log.info("Order {} was placed from the cart, removing its items", event.orderNumber());
        cartService.removeOrderedItems(event);
    }

    @KafkaHandler
    public void onCancelled(OrderCancelledEvent event) {
        // Nothing to do: a cancelled order does not put items back into the cart.
    }
}
