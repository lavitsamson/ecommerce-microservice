package com.ecommerce.productservice.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * Input for creating a product. Deliberately has no id, so a client cannot overwrite an existing product.
 * {@code initialStock} is passed on to inventory-service (in the product-created event) and not stored here.
 */
public record ProductRequest(
        @NotBlank @Size(max = 255) String name,
        @Size(max = 2000) String description,
        @NotNull @DecimalMin(value = "0.0", inclusive = false) @Digits(integer = 17, fraction = 2) BigDecimal price,
        @Min(0) @Max(1_000_000) Integer initialStock,
        @NotBlank @Size(max = 64)
        @Pattern(regexp = "[A-Za-z0-9._-]+", message = "may only contain letters, digits, dot, underscore and hyphen")
        String skuCode
) {
}
