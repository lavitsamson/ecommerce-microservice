package com.ecommerce.orderservice.controller;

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
@RestController
@RequestMapping("/api/order")
@RequiredArgsConstructor
public class OrderController {

    static final String USER_ID_HEADER = "X-User-Id";

    private final OrderService orderService;

    /** Returns 201 with status PENDING; poll {@code GET /api/order/{orderNumber}} for CONFIRMED / CANCELLED. */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderResponse placeOrder(@RequestHeader(USER_ID_HEADER) String userId,
                                    @Valid @RequestBody OrderRequest orderRequest) {
        return orderService.placeOrder(userId, orderRequest);
    }

    @GetMapping
    public List<OrderResponse> myOrders(@RequestHeader(USER_ID_HEADER) String userId) {
        return orderService.getOrders(userId);
    }

    @GetMapping("/{orderNumber}")
    public OrderResponse myOrder(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return orderService.getOrder(userId, orderNumber);
    }

    /**
     * Cancels a PENDING or CONFIRMED order of the current user; inventory-service then puts the
     * reserved stock back. 404 for someone else's order, 409 if it is already cancelled.
     */
    @PostMapping("/{orderNumber}/cancel")
    public OrderResponse cancel(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return orderService.cancelByCustomer(userId, orderNumber);
    }
}
