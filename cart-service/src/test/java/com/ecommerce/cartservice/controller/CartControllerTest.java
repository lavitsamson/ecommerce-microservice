package com.ecommerce.cartservice.controller;

import com.ecommerce.cartservice.security.TestTokens;
import org.springframework.http.HttpHeaders;
import com.ecommerce.cartservice.dto.AddItemsRequest;
import com.ecommerce.cartservice.dto.CartResponse;
import com.ecommerce.cartservice.exception.InvalidCartException;
import com.ecommerce.cartservice.exception.ServiceUnavailableException;
import com.ecommerce.cartservice.exception.NotFoundException;
import com.ecommerce.cartservice.service.CartService;
import feign.FeignException;
import feign.Request;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CartController.class)
class CartControllerTest {

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private CartService cartService;

    @Test
    void addUsesTheUserFromTheGatewayHeader() throws Exception {
        when(cartService.addItemToCart("42", "SKU-1", 2))
                .thenReturn(new CartResponse("42", List.of(new CartResponse.Item("SKU-1", 2))));

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("42"))
                .andExpect(jsonPath("$.items[0].skuCode").value("SKU-1"))
                .andExpect(jsonPath("$.items[0].quantity").value(2));
    }

    @Test
    void withoutATokenTheRequestNeverReachesTheController() throws Exception {
        // Even with the identity header the gateway would set: the service verifies the token itself.
        mvc.perform(post("/api/cart/add").header("X-User-Id", "42").param("skuCode", "SKU-1").param("quantity", "2"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON));
        verifyNoInteractions(cartService);
    }

    @Test
    void quantityOutOfRangeIsRejectedBeforeTheService() throws Exception {
        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "0"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors.quantity").exists());

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.quantity").exists());
        verifyNoInteractions(cartService);
    }

    @Test
    void blankOrMissingSkuIsRejected() throws Exception {
        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", " ").param("quantity", "1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.skuCode").exists());
        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("quantity", "1"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(cartService);
    }

    @Test
    void skuWithCharactersOutsideTheSkuAlphabetIsRejected() throws Exception {
        for (String sku : List.of("SKÜ-1", "SKU 1", "SKU/1")) {
            mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", sku).param("quantity", "1"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.skuCode").exists());
            mvc.perform(delete("/api/cart/remove").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", sku))
                    .andExpect(status().isBadRequest());
            mvc.perform(post("/api/cart/items").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"items\":[{\"skuCode\":\"" + sku + "\",\"quantity\":1}]}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors['items[0].skuCode']").exists());
        }
        verifyNoInteractions(cartService);
    }

    @Test
    void surroundingSpacesAreAllowedAndLeftToTheService() throws Exception {
        when(cartService.addItemToCart("42", " SKU-1 ", 1)).thenReturn(CartResponse.empty("42"));

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", " SKU-1 ").param("quantity", "1"))
                .andExpect(status().isOk());
    }

    @Test
    void nonNumericQuantityIsABadRequest() throws Exception {
        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "lots"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void unknownProductIsNotFound() throws Exception {
        when(cartService.addItemToCart(anyString(), anyString(), anyInt()))
                .thenThrow(new NotFoundException("Product with SKU X not found"));

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "X").param("quantity", "1"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Product with SKU X not found"));
    }

    @Test
    void cartRuleViolationIsABadRequest() throws Exception {
        when(cartService.addItemToCart(anyString(), anyString(), anyInt()))
                .thenThrow(new InvalidCartException("At most 100 units per product"));

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "50"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("At most 100 units per product"));
    }

    @Test
    void productServiceDownIsServiceUnavailable() throws Exception {
        Request request = Request.create(Request.HttpMethod.GET, "/api/products/validate", Map.of(), null,
                StandardCharsets.UTF_8, null);
        when(cartService.addItemToCart(anyString(), anyString(), anyInt()))
                .thenThrow(new FeignException.ServiceUnavailable("down", request, null, Map.of()));

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "1"))
                .andExpect(status().isServiceUnavailable());
    }

    @Test
    void openCircuitIsServiceUnavailableWithoutInternals() throws Exception {
        when(cartService.addItemToCart(anyString(), anyString(), anyInt()))
                .thenThrow(new ServiceUnavailableException("product-service", new RuntimeException("circuit open")));

        mvc.perform(post("/api/cart/add").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1").param("quantity", "1"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("A required service is unavailable. Please try again later."));
    }

    @Test
    void unexpectedErrorsDoNotLeakDetails() throws Exception {
        when(cartService.getCart(any())).thenThrow(new IllegalStateException("secret internals"));

        mvc.perform(get("/api/cart").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Unexpected error"));
    }

    @Test
    void bulkAddPassesTheLinesToTheService() throws Exception {
        List<AddItemsRequest.Item> lines = List.of(new AddItemsRequest.Item("SKU-1", 2), new AddItemsRequest.Item("SKU-2", 1));
        when(cartService.addItemsToCart("42", lines)).thenReturn(new CartResponse("42",
                List.of(new CartResponse.Item("SKU-1", 2), new CartResponse.Item("SKU-2", 1))));

        mvc.perform(post("/api/cart/items").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"skuCode\":\"SKU-1\",\"quantity\":2},{\"skuCode\":\"SKU-2\",\"quantity\":1}]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.items[1].skuCode").value("SKU-2"));
    }

    @Test
    void bulkAddRejectsInvalidBodiesBeforeTheService() throws Exception {
        String tooMany = "{\"items\":[" + String.join(",",
                Collections.nCopies(CartService.MAX_ITEMS_PER_REQUEST + 1, "{\"skuCode\":\"A\",\"quantity\":1}")) + "]}";
        for (String body : List.of(
                "{\"items\":[]}",
                "{}",
                "{\"items\":[null]}",
                "{\"items\":[{\"skuCode\":\" \",\"quantity\":1}]}",
                "{\"items\":[{\"skuCode\":\"A\",\"quantity\":0}]}",
                "{\"items\":[{\"skuCode\":\"A\",\"quantity\":101}]}",
                "{\"items\":[{\"skuCode\":\"A\"}]}",
                tooMany)) {
            mvc.perform(post("/api/cart/items").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.detail").value("Validation failed"));
        }
        verifyNoInteractions(cartService);
    }

    @Test
    void bulkAddWithUnknownProductsIsNotFound() throws Exception {
        when(cartService.addItemsToCart(anyString(), any()))
                .thenThrow(new NotFoundException("Products not found: X, Y"));

        mvc.perform(post("/api/cart/items").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"skuCode\":\"X\",\"quantity\":1},{\"skuCode\":\"Y\",\"quantity\":1}]}"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Products not found: X, Y"));
    }

    @Test
    void getAndRemove() throws Exception {
        when(cartService.getCart("42")).thenReturn(CartResponse.empty("42"));

        mvc.perform(get("/api/cart").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());

        mvc.perform(delete("/api/cart/remove").header(HttpHeaders.AUTHORIZATION, TestTokens.bearer("42")).param("skuCode", "SKU-1"))
                .andExpect(status().isNoContent());
        verify(cartService).removeItemFromCart("42", "SKU-1");
    }
}
