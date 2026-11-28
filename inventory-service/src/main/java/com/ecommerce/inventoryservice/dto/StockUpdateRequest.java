package com.ecommerce.inventoryservice.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** Admin: set the absolute stock level of a SKU (e.g. after a delivery or a stock count). */
public record StockUpdateRequest(@NotNull @Min(0) @Max(1_000_000) Integer quantity) {
}
