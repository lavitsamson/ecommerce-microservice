package com.ecommerce.orderservice.dto;

import java.math.BigDecimal;

public record ProductPriceResponse(String skuCode, BigDecimal price) {
}
