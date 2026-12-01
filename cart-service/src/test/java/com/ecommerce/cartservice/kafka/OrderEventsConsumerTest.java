package com.ecommerce.cartservice.kafka;

import com.ecommerce.cartservice.event.OrderCancelledEvent;
import com.ecommerce.cartservice.event.OrderPlacedEvent;
import com.ecommerce.cartservice.service.CartService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class OrderEventsConsumerTest {

    @Mock
    private CartService cartService;

    private OrderEventsConsumer consumer() {
        return new OrderEventsConsumer(cartService);
    }

    @Test
    void anOrderFromTheCartEmptiesIt() {
        OrderPlacedEvent event = new OrderPlacedEvent("o-1", List.of(new OrderPlacedEvent.Item("A", 1)), "42", true);
        consumer().onPlaced(event);
        verify(cartService).removeOrderedItems(event);
    }

    @Test
    void aDirectOrderAndACancellationLeaveTheCartAlone() {
        consumer().onPlaced(new OrderPlacedEvent("o-1", List.of(new OrderPlacedEvent.Item("A", 1)), "42", false));
        consumer().onCancelled(new OrderCancelledEvent("o-1"));
        verifyNoInteractions(cartService);
    }
}
