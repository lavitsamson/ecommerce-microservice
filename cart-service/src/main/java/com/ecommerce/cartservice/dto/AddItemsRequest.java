package com.ecommerce.cartservice.dto;

import com.ecommerce.cartservice.service.CartService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Body of {@code POST /api/cart/items}: several SKUs added in one all-or-nothing request. */
public record AddItemsRequest(
        @NotEmpty
        @Size(max = CartService.MAX_ITEMS_PER_REQUEST)
        List<@NotNull @Valid Item> items) {

    public record Item(
            @NotBlank @Size(max = 64)
            @Pattern(regexp = CartService.SKU_PATTERN, message = CartService.SKU_MESSAGE) String skuCode,
            @NotNull @Min(1) @Max(CartService.MAX_QUANTITY_PER_ITEM) Integer quantity) {
    }
}
