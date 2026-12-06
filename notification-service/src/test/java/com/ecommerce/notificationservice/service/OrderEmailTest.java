package com.ecommerce.notificationservice.service;

import com.ecommerce.notificationservice.event.OrderStatusChangedEvent;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OrderEmailTest {

    private static OrderStatusChangedEvent event(String status, String reason) {
        return new OrderStatusChangedEvent("o-1", "42", "a@example.com", status, reason, new BigDecimal("5.00"),
                List.of(new OrderStatusChangedEvent.Line("A", 2, new BigDecimal("2.50"))));
    }

    @Test
    void confirmed() {
        OrderEmail email = OrderEmail.of(event("CONFIRMED", null));
        assertThat(email.subject()).isEqualTo("Your order o-1 is confirmed");
        assertThat(email.body()).contains("paid and confirmed", "2 x A at 2.50", "Total: 5.00");
    }

    @Test
    void cancelledWithAndWithoutAReason() {
        assertThat(OrderEmail.of(event("CANCELLED", "Insufficient stock for A")).body())
                .contains("your order was cancelled: Insufficient stock for A.");
        assertThat(OrderEmail.of(event("CANCELLED", null)).body()).contains("your order was cancelled.\n");
    }

    @Test
    void otherStatusesAreNotEmailed() {
        assertThat(OrderEmail.of(event("AWAITING_PAYMENT", null))).isNull();
    }
}
