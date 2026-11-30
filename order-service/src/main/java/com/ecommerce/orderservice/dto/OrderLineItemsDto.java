package com.ecommerce.orderservice.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.NotNull;
import lombok.*;

/**
 * One requested line. There is intentionally no price: prices come from product-service.
 */
@Data
@AllArgsConstructor
@NoArgsConstructor
@Builder
public class OrderLineItemsDto {
    /** Same alphabet as product SKUs (surrounding spaces are trimmed); matched without regard to case. */
    @NotBlank
    @Size(max = 64)
    @Pattern(regexp = "\\s*[A-Za-z0-9._-]+\\s*", message = "may only contain letters, digits, dot, underscore and hyphen")
    private String skuCode;

    @NotNull
    @Min(1)
    @Max(100)
    private Integer quantity;
}
