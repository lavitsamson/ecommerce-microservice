package com.ecommerce.paymentservice.controller;

import com.ecommerce.paymentservice.dto.PaymentResponse;
import com.ecommerce.paymentservice.service.PaymentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The current user comes from the X-User-Id header, set from the verified JWT. */
@Tag(name = "Payments", description = "The payments for the current user's orders")
@RestController
@RequestMapping("/api/payments")
@RequiredArgsConstructor
public class PaymentController {

    static final String USER_ID_HEADER = "X-User-Id";

    private final PaymentService paymentService;

    @Operation(summary = "The payment for one of my orders",
            description = "status is CAPTURED, DECLINED (with reason) or REFUNDED (the order was cancelled). "
                    + "404 while the order has no payment yet (it is requested once the stock is reserved), "
                    + "and for someone else's order.")
    @GetMapping("/{orderNumber}")
    public PaymentResponse myPayment(@RequestHeader(USER_ID_HEADER) String userId, @PathVariable String orderNumber) {
        return paymentService.getPayment(userId, orderNumber);
    }
}
