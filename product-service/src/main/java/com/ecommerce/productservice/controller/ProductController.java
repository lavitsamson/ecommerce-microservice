package com.ecommerce.productservice.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import com.ecommerce.productservice.dto.PageResponse;
import com.ecommerce.productservice.dto.ProductPriceResponse;
import com.ecommerce.productservice.dto.ProductRequest;
import com.ecommerce.productservice.dto.ProductResponse;
import com.ecommerce.productservice.dto.ProductUpdateRequest;
import com.ecommerce.productservice.service.ProductService;

import java.util.List;

/**
 * Read endpoints are public. Write endpoints are restricted to ADMIN by the API gateway.
 */
@Tag(name = "Products", description = "The catalogue; reading is public, changes need the ADMIN role")
@RestController
@RequestMapping("/api/products")
public class ProductController {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 100;
    private static final String SORT_PATTERN = "(id|name|price)(,(asc|desc))?";

    private final ProductService service;

    public ProductController(ProductService service) {
        this.service = service;
    }

    /**
     * The catalogue, one page at a time: {@code GET /api/products?page=0&size=20&sort=price,desc}.
     * Sorting is limited to a few fields (any other value is a 400), and {@code id} is always the
     * last sort key so that pages never overlap or skip items with equal values.
     */
    @SecurityRequirements // no token needed
    @Operation(summary = "One page of the catalogue",
            description = "sort: id, name or price, optionally with ,asc or ,desc (anything else is a 400); id always breaks ties. size 1-100.")
    @GetMapping
    public PageResponse<ProductResponse> getAll(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "" + DEFAULT_PAGE_SIZE) @Min(1) @Max(MAX_PAGE_SIZE) int size,
            @RequestParam(defaultValue = "id") @Pattern(regexp = SORT_PATTERN,
                    message = "must be one of id, name, price, optionally followed by ,asc or ,desc") String sort) {
        return service.getProducts(PageRequest.of(page, size, toSort(sort)));
    }

    private static Sort toSort(String sort) {
        String[] parts = sort.split(",");
        Sort.Direction direction = parts.length > 1 && parts[1].equals("desc") ? Sort.Direction.DESC : Sort.Direction.ASC;
        Sort order = Sort.by(direction, parts[0]);
        return parts[0].equals("id") ? order : order.and(Sort.by("id"));
    }

    @SecurityRequirements // no token needed
    @Operation(summary = "One product",
            description = "404 if it does not exist.")
    @GetMapping("/{id}")
    public ProductResponse getOne(@PathVariable Long id) {
        return service.getProductById(id);
    }

    @Operation(summary = "Create a product (ADMIN)",
            description = "initialStock goes to inventory-service. 400 invalid fields, 409 SKU already exists (any case).")
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ProductResponse create(@Valid @RequestBody ProductRequest request) {
        return service.createProduct(request);
    }

    @Operation(summary = "Update name, description and price (ADMIN)",
            description = "The SKU cannot change. 404 if the product does not exist.")
    @PutMapping("/{id}")
    public ProductResponse update(@PathVariable Long id, @Valid @RequestBody ProductUpdateRequest request) {
        return service.updateProduct(id, request);
    }

    @Operation(summary = "Delete a product (ADMIN)",
            description = "Its stock row in inventory-service is removed too. 404 if it does not exist.")
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.deleteProduct(id);
    }

    @SecurityRequirements // no token needed
    @Operation(summary = "Whether a SKU exists (any case)")
    @GetMapping("/validate")
    public boolean isProductValid(@RequestParam String skuCode) {
        return service.isProductExists(skuCode);
    }

    /** Batch price lookup: GET /api/products/prices?skuCode=a&skuCode=b (used by order-service). */
    @SecurityRequirements // no token needed
    @Operation(summary = "Prices for several SKUs",
            description = "At most 100 SKUs; unknown SKUs are left out. Used by order-service.")
    @GetMapping("/prices")
    public List<ProductPriceResponse> getPrices(@RequestParam @NotEmpty @Size(max = 100) List<String> skuCode) {
        return service.getPrices(skuCode);
    }
}
