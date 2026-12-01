package com.ecommerce.inventoryservice.controller;

import com.ecommerce.inventoryservice.security.AdminMockMvc;
import org.springframework.context.annotation.Import;
import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.exception.NotFoundException;
import com.ecommerce.inventoryservice.service.InventoryService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InventoryController.class)
@Import(AdminMockMvc.class)
class InventoryControllerTest {

    @Autowired
    private MockMvc mvc;
    @MockitoBean
    private InventoryService service;

    @Test
    void singleSku() throws Exception {
        when(service.getStock("SKU-1")).thenReturn(new InventoryResponse("SKU-1", true, 3));

        mvc.perform(get("/api/inventory/SKU-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.skuCode").value("SKU-1"))
                .andExpect(jsonPath("$.inStock").value(true))
                .andExpect(jsonPath("$.quantity").value(3));
    }

    @Test
    void unknownSkuIsNotFound() throws Exception {
        when(service.getStock("NOPE")).thenThrow(new NotFoundException("No inventory for SKU NOPE"));

        mvc.perform(get("/api/inventory/NOPE"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.detail").value("No inventory for SKU NOPE"));
    }

    @Test
    void batch() throws Exception {
        when(service.getStock(List.of("A", "B"))).thenReturn(List.of(
                new InventoryResponse("A", true, 4), new InventoryResponse("B", false, 0)));

        mvc.perform(get("/api/inventory").param("skuCode", "A", "B"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[1].inStock").value(false));
    }

    @Test
    void batchNeedsBetweenOneAndHundredSkus() throws Exception {
        mvc.perform(get("/api/inventory")).andExpect(status().isBadRequest());

        String[] skus = IntStream.rangeClosed(1, 101).mapToObj(i -> "SKU-" + i).toArray(String[]::new);
        mvc.perform(get("/api/inventory").param("skuCode", skus))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.skuCode").exists());
        verifyNoInteractions(service);
    }

    @Test
    void skusOutsideTheSkuAlphabetAreRejected() throws Exception {
        // An accented SKU would match a plain one in MySQL's accent-insensitive collation.
        mvc.perform(get("/api/inventory/SKÜ-1")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.skuCode").exists());
        mvc.perform(get("/api/inventory").param("skuCode", "SKU-1", "SKÜ-1")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.skuCode").exists());
        mvc.perform(put("/api/inventory/SKU 1").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\": 1}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void setStock() throws Exception {
        when(service.setQuantity("SKU-1", 25)).thenReturn(new InventoryResponse("SKU-1", true, 25));

        mvc.perform(put("/api/inventory/SKU-1").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\": 25}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.quantity").value(25));
    }

    @Test
    void setStockValidatesTheQuantity() throws Exception {
        for (String body : List.of("{}", "{\"quantity\": -1}", "{\"quantity\": 1000001}")) {
            mvc.perform(put("/api/inventory/SKU-1").contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors.quantity").exists());
        }
        verifyNoInteractions(service);
    }

    @Test
    void setStockOfUnknownSkuIsNotFound() throws Exception {
        when(service.setQuantity(anyString(), anyInt())).thenThrow(new NotFoundException("No inventory for SKU NOPE"));

        mvc.perform(put("/api/inventory/NOPE").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\": 1}"))
                .andExpect(status().isNotFound());
    }
}
