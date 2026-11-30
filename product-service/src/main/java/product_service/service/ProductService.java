package product_service.service;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import product_service.dto.PageResponse;
import product_service.dto.ProductPriceResponse;
import product_service.dto.ProductRequest;
import product_service.dto.ProductResponse;
import product_service.dto.ProductUpdateRequest;
import product_service.event.ProductCreatedEvent;
import product_service.event.ProductDeletedEvent;
import product_service.exception.ConflictException;
import product_service.exception.NotFoundException;
import product_service.model.Product;
import product_service.repository.ProductRepository;

import java.util.List;

@Service
public class ProductService {
    private final ProductRepository repository;
    private final ApplicationEventPublisher events;

    public ProductService(ProductRepository repository, ApplicationEventPublisher events) {
        this.repository = repository;
        this.events = events;
    }

    /** One page of the catalogue. The caller chooses the order; {@code id} breaks ties (see controller). */
    @Transactional(readOnly = true)
    public PageResponse<ProductResponse> getProducts(Pageable pageable) {
        return PageResponse.from(repository.findAll(pageable).map(ProductResponse::from));
    }

    @Transactional(readOnly = true)
    public ProductResponse getProductById(Long id) {
        return ProductResponse.from(find(id));
    }

    /** Kafka events are queued here and sent by KafkaProducer after the commit. */
    @Transactional
    public ProductResponse createProduct(ProductRequest request) {
        String skuCode = request.skuCode().trim();
        if (repository.existsBySkuCode(skuCode)) {
            throw new ConflictException("A product with this SKU already exists");
        }

        // saveAndFlush: a concurrent insert of the same SKU fails here on the unique constraint (-> 409).
        Product saved = repository.saveAndFlush(Product.builder()
                .name(request.name().trim())
                .description(request.description())
                .price(request.price())
                .skuCode(skuCode)
                .build());

        int initialStock = request.initialStock() != null ? request.initialStock() : 0;
        events.publishEvent(new ProductCreatedEvent(saved.getSkuCode(), initialStock));
        return ProductResponse.from(saved);
    }

    /** Updates catalogue data only; inventory stores none of it, so no event is needed. */
    @Transactional
    public ProductResponse updateProduct(Long id, ProductUpdateRequest request) {
        Product product = find(id);
        product.setName(request.name().trim());
        product.setDescription(request.description());
        product.setPrice(request.price());
        return ProductResponse.from(product);
    }

    @Transactional
    public void deleteProduct(Long id) {
        Product product = find(id);
        repository.delete(product);
        events.publishEvent(new ProductDeletedEvent(product.getSkuCode()));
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

    private Product find(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Product not found"));
    }
}
