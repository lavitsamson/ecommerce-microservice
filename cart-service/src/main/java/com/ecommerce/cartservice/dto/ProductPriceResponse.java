package com.ecommerce.cartservice.dto;

import java.math.BigDecimal;

/** One entry of product-service's batch {@code /api/products/prices} answer. */
public record ProductPriceResponse(String skuCode, BigDecimal price) {
}
