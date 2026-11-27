package com.ecommerce.orderservice.dto;

import com.ecommerce.orderservice.model.Order;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record OrderResponse(String orderNumber,
                            LocalDateTime orderDate,
                            BigDecimal totalAmount,
                            List<Item> items) {

    public record Item(String skuCode, BigDecimal price, Integer quantity) {
    }

    public static OrderResponse from(Order order) {
        return new OrderResponse(
                order.getOrderNumber(),
                order.getOrderDate(),
                order.getTotalAmount(),
                order.getOrderLineItemsList().stream()
                        .map(i -> new Item(i.getSkuCode(), i.getPrice(), i.getQuantity()))
                        .toList());
    }
}
