package com.ecommerce.inventoryservice.controller;

import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.dto.StockUpdateRequest;
import com.ecommerce.inventoryservice.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Reads need a logged-in user; PUT is restricted to ADMIN by the API gateway. */
@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    private final InventoryService service;

    public InventoryController(InventoryService service) {
        this.service = service;
    }

    /** Batch check: GET /api/inventory?skuCode=a&skuCode=b */
    @GetMapping
    public List<InventoryResponse> getStock(@RequestParam @NotEmpty @Size(max = 100) List<String> skuCode) {
        return service.getStock(skuCode);
    }

    @GetMapping("/{skuCode}")
    public InventoryResponse getStock(@PathVariable String skuCode) {
        return service.getStock(skuCode);
    }

    @PutMapping("/{skuCode}")
    public InventoryResponse setStock(@PathVariable String skuCode, @Valid @RequestBody StockUpdateRequest request) {
        return service.setQuantity(skuCode, request.quantity());
    }
}
