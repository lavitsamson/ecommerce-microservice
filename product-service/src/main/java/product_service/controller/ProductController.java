package product_service.controller;

import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import product_service.dto.ProductPriceResponse;
import product_service.dto.ProductRequest;
import product_service.model.Product;
import product_service.service.ProductService;

import java.util.List;

/**
 * Read endpoints are public. Write endpoints are restricted to ADMIN by the API gateway.
 */
@RestController
@RequestMapping("/api/products")
public class ProductController {

    private final ProductService service;

    public ProductController(ProductService service) {
        this.service = service;
    }

    @GetMapping
    public List<Product> getAll() {
        return service.getAllProducts();
    }

    @GetMapping("/{id}")
    public Product getOne(@PathVariable Long id) {
        return service.getProductById(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Product create(@Valid @RequestBody ProductRequest request) {
        return service.createProduct(request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        service.deleteProduct(id);
    }

    @GetMapping("/validate")
    public boolean isProductValid(@RequestParam String skuCode) {
        return service.isProductExists(skuCode);
    }

    /** Batch price lookup: GET /api/products/prices?skuCode=a&skuCode=b (used by order-service). */
    @GetMapping("/prices")
    public List<ProductPriceResponse> getPrices(@RequestParam List<String> skuCode) {
        return service.getPrices(skuCode);
    }
}
