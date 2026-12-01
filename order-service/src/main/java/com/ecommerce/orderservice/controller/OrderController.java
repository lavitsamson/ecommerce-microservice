package com.ecommerce.orderservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.ecommerce.orderservice.dto.OrderRequest;
import com.ecommerce.orderservice.dto.OrderResponse;
import com.ecommerce.orderservice.service.OrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/**
 * The current user comes from the X-User-Id header set by the API gateway from the verified JWT.
 */
@Tag(name = "Orders", description = "The current user's orders")
@RestController
@RequestMapping("/api/order")
@RequiredArgsConstructor
public class OrderController {

    static final String USER_ID_HEADER = "X-User-Id";

    private final OrderService orderService;

    /** Returns 201 with status PENDING; poll {@code GET /api/order/{orderNumber}} for CONFIRMED / CANCELLED. */
    @Operation(summary = "Place an order",
            description = "Prices come from product-service, never from the request. Returns 201 with status PENDING; poll the order until it is CONFIRMED or CANCELLED. 400 unknown SKU, 409 not enough stock, 503 a required service is down.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse placeOrder(@RequestHeader(USER_ID_HEADER) String userId,
                                    @Valid @RequestBody OrderRequest orderRequest) {
        return orderService.placeOrder(userId, orderRequest);
    }

    @Operation(summary = "Order everything in my cart",
            description = "Like placing an order with the cart's lines; returns 201 with status PENDING. The cart is emptied of the ordered quantities a moment later (items added meanwhile stay). 400 empty cart, unknown SKU or more than 50 products; 409 not enough stock; 503 a required service is down.")
    @PostMapping("/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse checkout(@RequestHeader(USER_ID_HEADER) String userId) {
        return orderService.checkout(userId);
    }

    @Operation(summary = "My orders, newest first")
    @GetMapping
    public List<OrderResponse> myOrders(@RequestHeader(USER_ID_HEADER) String userId) {
        return orderService.getOrders(userId);
    }

    @Operation(summary = "One of my orders",
            description = "status is PENDING, CONFIRMED or CANCELLED (with statusReason). 404 for someone else's order.")
    @GetMapping("/{orderNumber}")
    public OrderResponse myOrder(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return orderService.getOrder(userId, orderNumber);
    }

    /**
     * Cancels a PENDING or CONFIRMED order of the current user; inventory-service then puts the
     * reserved stock back. 404 for someone else's order, 409 if it is already cancelled.
     */
    @Operation(summary = "Cancel one of my orders",
            description = "Allowed while PENDING or CONFIRMED; the reserved stock goes back to inventory. 404 for someone else's order, 409 if already cancelled.")
    @PostMapping("/{orderNumber}/cancel")
    public OrderResponse cancel(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return orderService.cancelByCustomer(userId, orderNumber);
    }
}
