package com.ecommerce.cartservice.controller;

import com.ecommerce.cartservice.model.Cart;
import com.ecommerce.cartservice.service.CartService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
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
    public Cart addItem(@RequestHeader(USER_ID_HEADER) String userId,
                        @RequestParam @NotBlank String skuCode,
                        @RequestParam @Min(1) @Max(100) int quantity) {
        return cartService.addItemToCart(userId, skuCode, quantity);
    }

    @GetMapping
    public Cart getCart(@RequestHeader(USER_ID_HEADER) String userId) {
        return cartService.getCart(userId);
    }

    @DeleteMapping("/remove")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeItem(@RequestHeader(USER_ID_HEADER) String userId,
                           @RequestParam @NotBlank String skuCode) {
        cartService.removeItemFromCart(userId, skuCode);
    }
}
