package com.ecommerce.orderservice.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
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
    @NotBlank
    private String skuCode;

    @NotNull
    @Min(1)
    @Max(100)
    private Integer quantity;
}
