package com.ecommerce.orderservice.controller;

import com.ecommerce.orderservice.security.TestTokens;
import org.springframework.http.HttpHeaders;
import com.ecommerce.orderservice.dto.OrderRequest;
import com.ecommerce.orderservice.dto.OrderResponse;
import com.ecommerce.orderservice.exception.ConflictException;
import com.ecommerce.orderservice.exception.InvalidOrderException;
import com.ecommerce.orderservice.exception.NotFoundException;
import com.ecommerce.orderservice.exception.OutOfStockException;
import com.ecommerce.orderservice.model.OrderStatus;
import com.ecommerce.orderservice.service.OrderService;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(OrderController.class)
class OrderControllerTest {

    private static final String ONE_LINE = """
            {"orderLineItemsDtoList": [{"skuCode": "A", "quantity": 2}]}
            """;

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private OrderService orderService;

    private static OrderResponse pending() {
        return new OrderResponse("o-1", OrderStatus.PENDING, null, LocalDateTime.of(2026, 1, 1, 12, 0),
                new BigDecimal("5.00"), List.of(new OrderResponse.Item("A", new BigDecimal("2.50"), 2)));
    }

    private org.springframework.test.web.servlet.ResultActions place(String body) throws Exception {
        return mvc.perform(post("/api/order").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42"))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    @Test
    void placeReturns201Pending() throws Exception {
        // The address comes from the token's email claim.
        when(orderService.placeOrder(eq("42"), eq("user42@example.com"), any(OrderRequest.class))).thenReturn(pending());

        place(ONE_LINE)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.orderNumber").value("o-1"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.totalAmount").value(5.00))
                .andExpect(jsonPath("$.items[0].price").value(2.50));
    }

    @Test
    void emptyOrderIsRejected() throws Exception {
        place("{\"orderLineItemsDtoList\": []}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.orderLineItemsDtoList").exists());
        place("{}").andExpect(status().isBadRequest());
        verifyNoInteractions(orderService);
    }

    @Test
    void invalidLinesAreRejectedWithTheirPath() throws Exception {
        place("{\"orderLineItemsDtoList\": [{\"skuCode\": \"\", \"quantity\": 0}]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['orderLineItemsDtoList[0].skuCode']").exists())
                .andExpect(jsonPath("$.errors['orderLineItemsDtoList[0].quantity']").exists());

        place("{\"orderLineItemsDtoList\": [{\"skuCode\": \"A\", \"quantity\": 101}]}")
                .andExpect(status().isBadRequest());

        // Only the SKU alphabet: an accented SKU would match a plain one in MySQL's collation.
        for (String sku : List.of("SKÜ-1", "SKU 1")) {
            place("{\"orderLineItemsDtoList\": [{\"skuCode\": \"" + sku + "\", \"quantity\": 1}]}")
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors['orderLineItemsDtoList[0].skuCode']").exists());
        }
        verifyNoInteractions(orderService);
    }

    @Test
    void atMostFiftyLines() throws Exception {
        String lines = IntStream.rangeClosed(1, 51)
                .mapToObj(i -> "{\"skuCode\": \"S" + i + "\", \"quantity\": 1}")
                .collect(Collectors.joining(","));
        place("{\"orderLineItemsDtoList\": [" + lines + "]}").andExpect(status().isBadRequest());
        verifyNoInteractions(orderService);
    }

    @Test
    void withoutATokenTheRequestNeverReachesTheController() throws Exception {
        // Even with the identity header the gateway would set: the service verifies the token itself.
        mvc.perform(post("/api/order").header("X-User-Id", "42").contentType(MediaType.APPLICATION_JSON).content(ONE_LINE))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(orderService);
    }

    @Test
    void domainErrorsMapToTheirStatus() throws Exception {
        when(orderService.placeOrder(any(), any(), any())).thenThrow(new InvalidOrderException("Unknown products: X"));
        place(ONE_LINE).andExpect(status().isBadRequest()).andExpect(jsonPath("$.detail").value("Unknown products: X"));

        doThrow(new OutOfStockException("Insufficient stock for: A")).when(orderService).placeOrder(any(), any(), any());
        place(ONE_LINE).andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
    }

    @Test
    void downstreamFailureIsServiceUnavailable() throws Exception {
        Request request = Request.create(Request.HttpMethod.GET, "/api/products/prices", Map.of(), null,
                StandardCharsets.UTF_8, null);
        when(orderService.placeOrder(any(), any(), any()))
                .thenThrow(new FeignException.InternalServerError("boom", request, null, Map.of()));

        place(ONE_LINE).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("A required service is unavailable. Please try again later."));
    }

    @Test
    void readsAreScopedToTheCaller() throws Exception {
        when(orderService.getOrders("42")).thenReturn(List.of(pending()));
        when(orderService.getOrder("42", "o-1")).thenReturn(pending());
        when(orderService.getOrder("7", "o-1")).thenThrow(new NotFoundException("Order not found"));

        mvc.perform(get("/api/order").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].orderNumber").value("o-1"));
        mvc.perform(get("/api/order/o-1").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42"))).andExpect(status().isOk());
        mvc.perform(get("/api/order/o-1").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("7"))).andExpect(status().isNotFound());
    }

    @Test
    void checkoutReturns201Pending() throws Exception {
        when(orderService.checkout("42", "user42@example.com")).thenReturn(pending());

        mvc.perform(post("/api/order/checkout").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void checkoutOfAnEmptyCartIsABadRequest() throws Exception {
        when(orderService.checkout("42", "user42@example.com")).thenThrow(new InvalidOrderException("The cart is empty"));

        mvc.perform(post("/api/order/checkout").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("The cart is empty"));
    }

    @Test
    void cancelReturnsTheCancelledOrder() throws Exception {
        when(orderService.cancelByCustomer("42", "o-1")).thenReturn(new OrderResponse("o-1", OrderStatus.CANCELLED,
                "Cancelled by customer", LocalDateTime.of(2026, 1, 1, 12, 0), new BigDecimal("5.00"), List.of()));

        mvc.perform(post("/api/order/o-1/cancel").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.statusReason").value("Cancelled by customer"));
    }

    @Test
    void cancelErrorsAreProblems() throws Exception {
        when(orderService.cancelByCustomer("7", "o-1")).thenThrow(new NotFoundException("Order not found"));
        when(orderService.cancelByCustomer("42", "o-1")).thenThrow(new ConflictException("Order is already cancelled"));

        mvc.perform(post("/api/order/o-1/cancel").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("7"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/order/o-1/cancel").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Order is already cancelled"));
        mvc.perform(post("/api/order/o-1/cancel")).andExpect(status().isUnauthorized()); // no token
    }
}
