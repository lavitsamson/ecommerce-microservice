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
 * The current user comes from the X-User-Id header, and their email address from X-User-Email, both
 * set from the verified JWT (by JwtAuthenticationFilter, whatever the request carried).
 */
@Tag(name = "Orders", description = "The current user's orders")
@RestController
@RequestMapping("/api/order")
@RequiredArgsConstructor
public class OrderController {

    static final String USER_ID_HEADER = "X-User-Id";
    static final String USER_EMAIL_HEADER = "X-User-Email";

    private final OrderService orderService;

    /** Returns 201 with status PENDING; poll {@code GET /api/order/{orderNumber}} for CONFIRMED / CANCELLED. */
    @Operation(summary = "Place an order",
            description = "Prices come from product-service, never from the request. Returns 201 with status PENDING; poll the order until it is CONFIRMED (stock reserved and paid) or CANCELLED. The outcome is also emailed. 400 unknown SKU, 409 not enough stock, 503 a required service is down.")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse placeOrder(@RequestHeader(USER_ID_HEADER) String userId,
                                    @RequestHeader(value = USER_EMAIL_HEADER, required = false) String email,
                                    @Valid @RequestBody OrderRequest orderRequest) {
        return orderService.placeOrder(userId, email, orderRequest);
    }

    @Operation(summary = "Order everything in my cart",
            description = "Like placing an order with the cart's lines; returns 201 with status PENDING. The cart is emptied of the ordered quantities a moment later (items added meanwhile stay). 400 empty cart, unknown SKU or more than 50 products; 409 not enough stock; 503 a required service is down.")
    @PostMapping("/checkout")
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse checkout(@RequestHeader(USER_ID_HEADER) String userId,
                                  @RequestHeader(value = USER_EMAIL_HEADER, required = false) String email) {
        return orderService.checkout(userId, email);
    }

    @Operation(summary = "My orders, newest first")
    @GetMapping
    public List<OrderResponse> myOrders(@RequestHeader(USER_ID_HEADER) String userId) {
        return orderService.getOrders(userId);
    }

    @Operation(summary = "One of my orders",
            description = "status is PENDING (stock being reserved), AWAITING_PAYMENT, CONFIRMED (paid) or CANCELLED (with statusReason). 404 for someone else's order.")
    @GetMapping("/{orderNumber}")
    public OrderResponse myOrder(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return orderService.getOrder(userId, orderNumber);
    }

    /**
     * Cancels an order of the current user that is not cancelled yet; inventory-service then puts the
     * reserved stock back and payment-service refunds the payment, if any. 404 for someone else's
     * order, 409 if it is already cancelled.
     */
    @Operation(summary = "Cancel one of my orders",
            description = "Allowed until the order is cancelled; the reserved stock goes back to inventory and a captured payment is refunded. 404 for someone else's order, 409 if already cancelled.")
    @PostMapping("/{orderNumber}/cancel")
    public OrderResponse cancel(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return orderService.cancelByCustomer(userId, orderNumber);
    }
}
