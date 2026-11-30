package com.ecommerce.cartservice.controller;

import com.ecommerce.cartservice.dto.AddItemsRequest;
import com.ecommerce.cartservice.dto.CartResponse;
import com.ecommerce.cartservice.service.CartService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/**
 * The current user is identified by the X-User-Id header, which the API gateway sets from the
 * verified JWT (and strips from client requests). It is never taken from request parameters.
 */
@RestController
@RequestMapping("/api/cart")
@RequiredArgsConstructor
public class CartController {

    static final String USER_ID_HEADER = "X-User-Id";

    private final CartService cartService;

    @PostMapping("/add")
    public CartResponse addItem(@RequestHeader(USER_ID_HEADER) String userId,
                                @RequestParam @NotBlank @Size(max = 64)
                                @Pattern(regexp = CartService.SKU_PATTERN, message = CartService.SKU_MESSAGE) String skuCode,
                                @RequestParam @Min(1) @Max(CartService.MAX_QUANTITY_PER_ITEM) int quantity) {
        return cartService.addItemToCart(userId, skuCode, quantity);
    }

    /** Bulk add: {@code {"items":[{"skuCode":"A","quantity":2}, ...]}}, all or nothing. */
    @PostMapping("/items")
    public CartResponse addItems(@RequestHeader(USER_ID_HEADER) String userId,
                                 @Valid @RequestBody AddItemsRequest request) {
        return cartService.addItemsToCart(userId, request.items());
    }

    @GetMapping
    public CartResponse getCart(@RequestHeader(USER_ID_HEADER) String userId) {
        return cartService.getCart(userId);
    }

    @DeleteMapping("/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeItem(@RequestHeader(USER_ID_HEADER) String userId,
                           @RequestParam @NotBlank @Size(max = 64)
                           @Pattern(regexp = CartService.SKU_PATTERN, message = CartService.SKU_MESSAGE) String skuCode) {
        cartService.removeItemFromCart(userId, skuCode);
    }
}
