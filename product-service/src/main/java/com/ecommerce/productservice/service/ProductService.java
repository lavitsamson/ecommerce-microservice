package com.ecommerce.productservice.service;

import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ecommerce.productservice.config.KafkaTopicConfig;
import com.ecommerce.productservice.dto.PageResponse;
import com.ecommerce.productservice.dto.ProductPriceResponse;
import com.ecommerce.productservice.dto.ProductRequest;
import com.ecommerce.productservice.dto.ProductResponse;
import com.ecommerce.productservice.dto.ProductUpdateRequest;
import com.ecommerce.productservice.event.ProductCreatedEvent;
import com.ecommerce.productservice.event.ProductDeletedEvent;
import com.ecommerce.productservice.exception.ConflictException;
import com.ecommerce.productservice.exception.NotFoundException;
import com.ecommerce.productservice.model.Product;
import com.ecommerce.productservice.outbox.Outbox;
import com.ecommerce.productservice.repository.ProductRepository;

import java.util.List;

@Service
public class ProductService {
    private final ProductRepository repository;
    private final Outbox outbox;

    public ProductService(ProductRepository repository, Outbox outbox) {
        this.repository = repository;
        this.outbox = outbox;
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

    /** Kafka events are stored in the outbox with the change and sent by the outbox relay. */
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
        outbox.add(KafkaTopicConfig.PRODUCT_EVENTS_TOPIC, saved.getSkuCode(), ProductCreatedEvent.TYPE,
                new ProductCreatedEvent(saved.getSkuCode(), initialStock));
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
        outbox.add(KafkaTopicConfig.PRODUCT_EVENTS_TOPIC, product.getSkuCode(), ProductDeletedEvent.TYPE,
                new ProductDeletedEvent(product.getSkuCode()));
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
