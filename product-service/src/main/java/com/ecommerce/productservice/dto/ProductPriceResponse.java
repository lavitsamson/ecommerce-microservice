package com.ecommerce.productservice.dto;

import java.math.BigDecimal;

public record ProductPriceResponse(String skuCode, BigDecimal price) {
}
