package com.ecommerce.productservice.service;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.cache.annotation.Caching;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.ecommerce.productservice.config.CacheConfig;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Catalogue reads are cached (see {@link CacheConfig}): products by id, catalogue pages, and prices
 * by SKU. Every change empties the entries it affects, after the commit.
 */
@Service
public class ProductService {
    private final ProductRepository repository;
    private final Outbox outbox;
    private final Cache productsBySku;

    public ProductService(ProductRepository repository, Outbox outbox, CacheManager caches) {
        this.repository = repository;
        this.outbox = outbox;
        this.productsBySku = caches.getCache(CacheConfig.PRODUCTS_BY_SKU);
    }

    /** One page of the catalogue. The caller chooses the order; {@code id} breaks ties (see controller). */
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.PRODUCT_PAGES,
            key = "#pageable.pageNumber + ':' + #pageable.pageSize + ':' + #pageable.sort")
    public PageResponse<ProductResponse> getProducts(Pageable pageable) {
        return PageResponse.from(repository.findAll(pageable).map(ProductResponse::from));
    }

    /** Not found is not cached: the exception passes through. */
    @Transactional(readOnly = true)
    @Cacheable(cacheNames = CacheConfig.PRODUCTS, key = "#id")
    public ProductResponse getProductById(Long id) {
        return ProductResponse.from(find(id));
    }

    /**
     * Kafka events are stored in the outbox with the change and sent by the outbox relay. Unknown
     * SKUs are never cached, so only the catalogue pages change.
     */
    @Transactional
    @CacheEvict(cacheNames = CacheConfig.PRODUCT_PAGES, allEntries = true)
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
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.PRODUCTS, key = "#id"),
            @CacheEvict(cacheNames = CacheConfig.PRODUCT_PAGES, allEntries = true)})
    public ProductResponse updateProduct(Long id, ProductUpdateRequest request) {
        Product product = find(id);
        productsBySku.evict(skuKey(product.getSkuCode()));
        product.setName(request.name().trim());
        product.setDescription(request.description());
        product.setPrice(request.price());
        return ProductResponse.from(product);
    }

    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheConfig.PRODUCTS, key = "#id"),
            @CacheEvict(cacheNames = CacheConfig.PRODUCT_PAGES, allEntries = true)})
    public void deleteProduct(Long id) {
        Product product = find(id);
        productsBySku.evict(skuKey(product.getSkuCode()));
        repository.delete(product);
        outbox.add(KafkaTopicConfig.PRODUCT_EVENTS_TOPIC, product.getSkuCode(), ProductDeletedEvent.TYPE,
                new ProductDeletedEvent(product.getSkuCode()));
    }

    @Transactional(readOnly = true)
    public boolean isProductExists(String skuCode) {
        return !getPrices(List.of(skuCode)).isEmpty();
    }

    /**
     * Authoritative prices for the given SKUs (any case), in the product's own spelling; unknown SKUs
     * are omitted. Cached SKUs are answered from the cache and only the others are queried, in one
     * query. Unknown SKUs are not cached, so a product created a moment ago is found.
     */
    @Transactional(readOnly = true)
    public List<ProductPriceResponse> getPrices(List<String> skuCodes) {
        Map<String, ProductPriceResponse> found = new LinkedHashMap<>();
        List<String> missing = new ArrayList<>();
        for (String skuCode : skuCodes) {
            String key = skuKey(skuCode);
            if (found.containsKey(key)) {
                continue;
            }
            ProductPriceResponse cached = productsBySku.get(key, ProductPriceResponse.class);
            if (cached != null) {
                found.put(key, cached);
            } else {
                missing.add(skuCode);
            }
        }
        if (!missing.isEmpty()) {
            for (Product product : repository.findBySkuCodeIn(missing)) {
                ProductPriceResponse price = new ProductPriceResponse(product.getSkuCode(), product.getPrice());
                productsBySku.put(skuKey(product.getSkuCode()), price);
                found.putIfAbsent(skuKey(product.getSkuCode()), price);
            }
        }
        return List.copyOf(found.values());
    }

    /** SKUs match without regard to case (as in MySQL); the SKU alphabet is plain ASCII. */
    private static String skuKey(String skuCode) {
        return skuCode.trim().toLowerCase(Locale.ROOT);
    }

    private Product find(Long id) {
        return repository.findById(id).orElseThrow(() -> new NotFoundException("Product not found"));
    }
}
