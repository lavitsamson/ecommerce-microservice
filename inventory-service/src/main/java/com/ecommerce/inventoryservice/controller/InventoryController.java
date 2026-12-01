package com.ecommerce.inventoryservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.dto.StockUpdateRequest;
import com.ecommerce.inventoryservice.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Reads need a logged-in user; PUT is restricted to ADMIN by the API gateway. */
@Tag(name = "Inventory", description = "Stock per SKU")
@RestController
@RequestMapping("/api/inventory")
public class InventoryController {

    /** The characters product-service allows in a SKU; only plain ASCII reaches MySQL's accent-insensitive collation. */
    static final String SKU_PATTERN = "[A-Za-z0-9._-]+";
    static final String SKU_MESSAGE = "may only contain letters, digits, dot, underscore and hyphen";

    private final InventoryService service;

    public InventoryController(InventoryService service) {
        this.service = service;
    }

    /** Batch check: GET /api/inventory?skuCode=a&skuCode=b */
    @Operation(summary = "Stock for several SKUs",
            description = "At most 100 SKUs, matched without regard to case; unknown SKUs are reported with quantity 0.")
    @GetMapping
    public List<InventoryResponse> getStock(@RequestParam @NotEmpty @Size(max = 100)
            List<@Pattern(regexp = SKU_PATTERN, message = SKU_MESSAGE) String> skuCode) {
        return service.getStock(skuCode);
    }

    @Operation(summary = "Stock for one SKU",
            description = "404 if there is no stock row for it.")
    @GetMapping("/{skuCode}")
    public InventoryResponse getStock(@PathVariable @Pattern(regexp = SKU_PATTERN, message = SKU_MESSAGE) String skuCode) {
        return service.getStock(skuCode);
    }

    @Operation(summary = "Set the stock level (ADMIN)",
            description = "Absolute quantity, at least 0. 404 if there is no stock row for the SKU.")
    @PutMapping("/{skuCode}")
    public InventoryResponse setStock(@PathVariable @Pattern(regexp = SKU_PATTERN, message = SKU_MESSAGE) String skuCode, @Valid @RequestBody StockUpdateRequest request) {
        return service.setQuantity(skuCode, request.quantity());
    }
}
