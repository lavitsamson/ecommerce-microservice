package product_service.service;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import product_service.dto.ProductPriceResponse;
import product_service.dto.ProductRequest;
import product_service.event.KafkaProducer;
import product_service.event.ProductCreatedEvent;
import product_service.model.Product;
import product_service.repository.ProductRepository;

import java.util.List;

@Service
public class ProductService {
    private final ProductRepository repository;
    private final KafkaProducer kafkaProducer;

    public ProductService(ProductRepository repository, KafkaProducer kafkaProducer) {
        this.repository = repository;
        this.kafkaProducer = kafkaProducer;
    }

    @Transactional(readOnly = true)
    public List<Product> getAllProducts() {
        return repository.findAll();
    }

    @Transactional(readOnly = true)
    public Product getProductById(Long id) {
        return repository.findById(id)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found"));
    }

    @Transactional
    public Product createProduct(ProductRequest request) {
        String skuCode = request.skuCode().trim();
        if (repository.existsBySkuCode(skuCode)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A product with this SKU already exists");
        }

        Product savedProduct = repository.save(Product.builder()
                .name(request.name().trim())
                .description(request.description())
                .price(request.price())
                .stock(request.stock())
                .skuCode(skuCode)
                .build());

        kafkaProducer.sendProductCreatedEvent(new ProductCreatedEvent(
                savedProduct.getSkuCode(),
                savedProduct.getStock(),
                savedProduct.getPrice()
        ));
        return savedProduct;
    }

    @Transactional
    public void deleteProduct(Long id) {
        if (!repository.existsById(id)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Product not found");
        }
        repository.deleteById(id);
    }

    @Transactional(readOnly = true)
    public boolean isProductExists(String skuCode) {
        return repository.existsBySkuCode(skuCode);
    }

    /** Authoritative prices for the given SKUs; unknown SKUs are omitted. */
    @Transactional(readOnly = true)
    public List<ProductPriceResponse> getPrices(List<String> skuCodes) {
        return repository.findBySkuCodeIn(skuCodes).stream()
                .map(p -> new ProductPriceResponse(p.getSkuCode(), p.getPrice()))
                .toList();
    }
}
