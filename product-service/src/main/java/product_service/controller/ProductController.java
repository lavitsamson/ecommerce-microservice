package product_service.controller;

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
import product_service.dto.PageResponse;
import product_service.dto.ProductPriceResponse;
import product_service.dto.ProductRequest;
import product_service.dto.ProductResponse;
import product_service.dto.ProductUpdateRequest;
import product_service.service.ProductService;

import java.util.List;

/**
 * Read endpoints are public. Write endpoints are restricted to ADMIN by the API gateway.
 */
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

    @GetMapping("/{id}")
    public ProductResponse getOne(@PathVariable Long id) {
        return service.getProductById(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ProductResponse create(@Valid @RequestBody ProductRequest request) {
        return service.createProduct(request);
    }

    @PutMapping("/{id}")
    public ProductResponse update(@PathVariable Long id, @Valid @RequestBody ProductUpdateRequest request) {
        return service.updateProduct(id, request);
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
    public List<ProductPriceResponse> getPrices(@RequestParam @NotEmpty @Size(max = 100) List<String> skuCode) {
        return service.getPrices(skuCode);
    }
}
