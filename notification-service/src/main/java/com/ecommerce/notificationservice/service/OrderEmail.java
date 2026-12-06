package com.ecommerce.notificationservice.service;

import com.ecommerce.notificationservice.event.OrderStatusChangedEvent;

import java.math.BigDecimal;
import java.util.List;

/** The email for an order status: plain text, built only from the event. */
public record OrderEmail(String subject, String body) {

    static final String CONFIRMED = "CONFIRMED";
    static final String CANCELLED = "CANCELLED";

    /** @return the email, or null if the status is not one customers are told about */
    public static OrderEmail of(OrderStatusChangedEvent event) {
        String orderNumber = event.orderNumber();
        return switch (event.status()) {
            case CONFIRMED -> new OrderEmail("Your order " + orderNumber + " is confirmed",
                    "Hello,\n\nthank you for your order. It is paid and confirmed.\n\n" + summary(event));
            case CANCELLED -> new OrderEmail("Your order " + orderNumber + " was cancelled",
                    "Hello,\n\nyour order was cancelled"
                            + (event.reason() != null ? ": " + event.reason() : "") + ".\n"
                            + "If you were charged, the payment is refunded.\n\n" + summary(event));
            default -> null;
        };
    }

    private static String summary(OrderStatusChangedEvent event) {
        StringBuilder text = new StringBuilder("Order ").append(event.orderNumber()).append('\n');
        List<OrderStatusChangedEvent.Line> items = event.items() != null ? event.items() : List.of();
        for (OrderStatusChangedEvent.Line line : items) {
            text.append("  ").append(line.quantity()).append(" x ").append(line.skuCode())
                    .append(" at ").append(money(line.price())).append('\n');
        }
        return text.append("Total: ").append(money(event.totalAmount())).append('\n').toString();
    }

    private static String money(BigDecimal amount) {
        return amount != null ? amount.toPlainString() : "-";
    }
}
