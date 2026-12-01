package com.ecommerce.productservice.controller;

import com.ecommerce.productservice.security.AdminMockMvc;
import org.springframework.context.annotation.Import;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import com.ecommerce.productservice.dto.PageResponse;
import com.ecommerce.productservice.dto.ProductPriceResponse;
import com.ecommerce.productservice.dto.ProductRequest;
import com.ecommerce.productservice.dto.ProductResponse;
import com.ecommerce.productservice.exception.ConflictException;
import com.ecommerce.productservice.exception.NotFoundException;
import com.ecommerce.productservice.service.ProductService;

import java.math.BigDecimal;
import java.util.List;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ProductController.class)
@Import(AdminMockMvc.class)
class ProductControllerTest {

    private static final String VALID_PRODUCT = """
            {"name": "Phone", "description": "A phone", "price": 199.99, "initialStock": 5, "skuCode": "SKU-1"}
            """;

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private ProductService service;

    private static ProductResponse phone() {
        return new ProductResponse(10L, "Phone", "A phone", new BigDecimal("199.99"), "SKU-1");
    }

    @Test
    void createReturns201() throws Exception {
        when(service.createProduct(any(ProductRequest.class))).thenReturn(phone());

        mvc.perform(post("/api/products").contentType(MediaType.APPLICATION_JSON).content(VALID_PRODUCT))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(10))
                .andExpect(jsonPath("$.skuCode").value("SKU-1"));
    }

    @Test
    void invalidProductListsTheFailingFields() throws Exception {
        String body = """
                {"name": "", "price": -1, "initialStock": -5, "skuCode": "bad sku!"}
                """;
        mvc.perform(post("/api/products").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("Validation failed"))
                .andExpect(jsonPath("$.errors.name").exists())
                .andExpect(jsonPath("$.errors.price").exists())
                .andExpect(jsonPath("$.errors.initialStock").exists())
                .andExpect(jsonPath("$.errors.skuCode").value("may only contain letters, digits, dot, underscore and hyphen"));
        verifyNoInteractions(service);
    }

    @Test
    void priceWithMoreThanTwoDecimalsIsRejected() throws Exception {
        String body = """
                {"name": "Phone", "price": 1.999, "skuCode": "SKU-1"}
                """;
        mvc.perform(post("/api/products").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.price").exists());
    }

    @Test
    void duplicateSkuIsAConflict() throws Exception {
        when(service.createProduct(any())).thenThrow(new ConflictException("A product with this SKU already exists"));

        mvc.perform(post("/api/products").contentType(MediaType.APPLICATION_JSON).content(VALID_PRODUCT))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("A product with this SKU already exists"));
    }

    @Test
    void readOneAndAll() throws Exception {
        when(service.getProductById(10L)).thenReturn(phone());
        when(service.getProducts(any())).thenReturn(new PageResponse<>(List.of(phone()), 0, 20, 1, 1));

        mvc.perform(get("/api/products/10")).andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Phone"));
        mvc.perform(get("/api/products")).andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(10))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").value(1))
                .andExpect(jsonPath("$.totalPages").value(1));
    }

    @Test
    void listDefaultsToTheFirstPageOf20ById() throws Exception {
        when(service.getProducts(any())).thenReturn(new PageResponse<>(List.of(), 0, 20, 0, 0));

        mvc.perform(get("/api/products")).andExpect(status().isOk());

        verify(service).getProducts(PageRequest.of(0, 20, Sort.by("id")));
    }

    @Test
    void sortFieldAndDirectionAreAppliedWithIdAsTieBreaker() throws Exception {
        when(service.getProducts(any())).thenReturn(new PageResponse<>(List.of(), 2, 5, 0, 0));

        mvc.perform(get("/api/products").param("page", "2").param("size", "5").param("sort", "price,desc"))
                .andExpect(status().isOk());

        verify(service).getProducts(PageRequest.of(2, 5, Sort.by(Sort.Direction.DESC, "price").and(Sort.by("id"))));
    }

    @ParameterizedTest
    @CsvSource({
            "page, -1",
            "size, 0",
            "size, 101",
            "sort, description",
            "sort, 'price,sideways'",
            "sort, 'name;drop table'",
    })
    void invalidPagingParametersAreBadRequests(String parameter, String value) throws Exception {
        mvc.perform(get("/api/products").param(parameter, value))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors." + parameter).exists());

        verifyNoInteractions(service);
    }

    @Test
    void unknownIdIsNotFound() throws Exception {
        when(service.getProductById(anyLong())).thenThrow(new NotFoundException("Product not found"));

        mvc.perform(get("/api/products/99")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.detail").value("Product not found"));
    }

    @Test
    void nonNumericIdIsABadRequest() throws Exception {
        mvc.perform(get("/api/products/abc")).andExpect(status().isBadRequest());
    }

    @Test
    void updateValidatesTheBody() throws Exception {
        mvc.perform(put("/api/products/10").contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Phone\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.price").exists());
        verifyNoInteractions(service);
    }

    @Test
    void deleteReturns204AndUnknownIs404() throws Exception {
        mvc.perform(delete("/api/products/10")).andExpect(status().isNoContent());
        verify(service).deleteProduct(10L);

        doThrow(new NotFoundException("Product not found")).when(service).deleteProduct(99L);
        mvc.perform(delete("/api/products/99")).andExpect(status().isNotFound());
    }

    @Test
    void validateEndpoint() throws Exception {
        when(service.isProductExists("SKU-1")).thenReturn(true);

        mvc.perform(get("/api/products/validate").param("skuCode", "SKU-1"))
                .andExpect(status().isOk()).andExpect(content().string("true"));
        mvc.perform(get("/api/products/validate").param("skuCode", "NOPE"))
                .andExpect(status().isOk()).andExpect(content().string("false"));
    }

    @Test
    void batchPrices() throws Exception {
        when(service.getPrices(List.of("SKU-1", "SKU-2")))
                .thenReturn(List.of(new ProductPriceResponse("SKU-1", new BigDecimal("5.50"))));

        mvc.perform(get("/api/products/prices").param("skuCode", "SKU-1", "SKU-2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].skuCode").value("SKU-1"))
                .andExpect(jsonPath("$[0].price").value(5.50));
    }

    @Test
    void batchPricesIsCappedAt100Skus() throws Exception {
        String[] skus = IntStream.rangeClosed(1, 101).mapToObj(i -> "SKU-" + i).toArray(String[]::new);

        mvc.perform(get("/api/products/prices").param("skuCode", skus))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.skuCode").exists());
        verifyNoInteractions(service);
    }

    @Test
    void batchPricesNeedsAtLeastOneSku() throws Exception {
        mvc.perform(get("/api/products/prices")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void unexpectedErrorsDoNotLeakDetails() throws Exception {
        when(service.getProducts(any())).thenThrow(new IllegalStateException("secret internals"));

        mvc.perform(get("/api/products")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.detail").value("Unexpected error"))
                .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("secret"))));
    }
}
