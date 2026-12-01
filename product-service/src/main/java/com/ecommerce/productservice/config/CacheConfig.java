package com.ecommerce.productservice.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCacheManager;
import org.springframework.cache.transaction.TransactionAwareCacheManagerProxy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.List;

/**
 * In-memory caches (Caffeine) for catalogue reads, which outnumber changes by far: order-service and
 * cart-service look up prices on every request.
 * <ul>
 *   <li>Every change to a product empties its entries (see ProductService). The manager is
 *       transaction-aware: that happens only after the commit, so a concurrent read cannot put the
 *       old value straight back from a database that has not changed yet.</li>
 *   <li>Entries also expire after {@code product.cache.ttl}. With one instance that is only a safety
 *       net; with several, each has its own cache, and the TTL bounds how long another instance can
 *       serve a value that was changed elsewhere. A shared cache (Redis) would remove that window.</li>
 *   <li>Hits and misses are recorded, so they show up in Prometheus as {@code cache_gets_total}.</li>
 * </ul>
 */
@Configuration
@EnableCaching
public class CacheConfig {

    /** ProductResponse by id. */
    public static final String PRODUCTS = "products";
    /** Catalogue pages (PageResponse) by page, size and sort. */
    public static final String PRODUCT_PAGES = "productPages";
    /** ProductPriceResponse by lower-case SKU (SKUs match without regard to case). */
    public static final String PRODUCTS_BY_SKU = "productsBySku";

    @Bean
    public CacheManager cacheManager(@Value("${product.cache.ttl:60s}") Duration ttl,
                                     @Value("${product.cache.max-size:10000}") long maxSize) {
        CaffeineCacheManager caffeine = new CaffeineCacheManager();
        caffeine.setCaffeine(Caffeine.newBuilder().expireAfterWrite(ttl).maximumSize(maxSize).recordStats());
        caffeine.setAllowNullValues(false);
        // A fixed set: an unknown cache name is an error instead of a new, unmonitored cache.
        caffeine.setCacheNames(List.of(PRODUCTS, PRODUCT_PAGES, PRODUCTS_BY_SKU));
        return new TransactionAwareCacheManagerProxy(caffeine);
    }
}
