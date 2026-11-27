package com.ecommerce.inventoryservice.controller;

import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.service.InventoryService;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    private final InventoryService service;

    public InventoryController(InventoryService service) {
        this.service = service;
    }

    /** Batch check: GET /api/inventory?skuCode=a&skuCode=b */
    @GetMapping
    public List<InventoryResponse> isInStock(@RequestParam List<String> skuCode) {
        return service.isInStock(skuCode);
    }

    @GetMapping("/{skuCode}")
    public boolean isInStock(@PathVariable String skuCode) {
        return service.isInStock(skuCode);
    }
}
