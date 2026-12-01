package com.ecommerce.productservice.service;

import com.ecommerce.productservice.config.CacheConfig;
import com.ecommerce.productservice.dto.ProductPriceResponse;
import com.ecommerce.productservice.dto.ProductRequest;
import com.ecommerce.productservice.dto.ProductUpdateRequest;
import com.ecommerce.productservice.exception.NotFoundException;
import com.ecommerce.productservice.model.Product;
import com.ecommerce.productservice.outbox.Outbox;
import com.ecommerce.productservice.repository.ProductRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The real caches (CacheConfig) in front of ProductService, with a mocked repository to count the
 * database queries. No transaction is active here, so evictions take effect immediately.
 */
@SpringBootTest(classes = {CacheConfig.class, ProductService.class})
class ProductCachingTest {

    @Autowired
    private ProductService service;
    @Autowired
    private CacheManager caches;
    @MockitoBean
    private ProductRepository repository;
    @MockitoBean
    private Outbox outbox;

    /** The "database": products by SKU, compared without regard to case like MySQL. */
    private final Map<String, Product> db = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);

    private Product stored(long id, String sku, String price) {
        Product product = Product.builder().id(id).name("P" + id).skuCode(sku).price(new BigDecimal(price)).build();
        db.put(sku, product);
        when(repository.findById(id)).thenAnswer(inv -> Optional.ofNullable(db.get(sku)));
        return product;
    }

    @BeforeEach
    void setUp() {
        caches.getCacheNames().forEach(name -> caches.getCache(name).clear());
        when(repository.findBySkuCodeIn(anyCollection())).thenAnswer(inv -> ((Collection<?>) inv.getArgument(0)).stream()
                .map(sku -> db.get((String) sku)).filter(p -> p != null).distinct().toList());
    }

    @Test
    void aProductIsReadOnceUntilItChanges() {
        stored(1, "SKU-1", "5.50");

        service.getProductById(1L);
        service.getProductById(1L);
        verify(repository, times(1)).findById(1L);

        service.updateProduct(1L, new ProductUpdateRequest("Renamed", null, new BigDecimal("6.00")));
        assertThat(service.getProductById(1L).name()).isEqualTo("Renamed");
        verify(repository, times(3)).findById(1L); // the update's own read, then the reload
    }

    @Test
    void notFoundIsNotCached() {
        when(repository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getProductById(99L)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.getProductById(99L)).isInstanceOf(NotFoundException.class);
        verify(repository, times(2)).findById(99L);
    }

    @Test
    void onlyUncachedSkusAreQueriedInAnyCase() {
        stored(1, "SKU-1", "5.50");
        stored(2, "SKU-2", "1.00");
        stored(3, "SKU-3", "2.00");
        service.getPrices(List.of("SKU-1", "SKU-2"));
        clearInvocations(repository);

        List<ProductPriceResponse> prices = service.getPrices(List.of("sku-1", "SKU-3", "Sku-1"));

        verify(repository).findBySkuCodeIn(List.of("SKU-3"));
        assertThat(prices).containsExactly(
                new ProductPriceResponse("SKU-1", new BigDecimal("5.50")),
                new ProductPriceResponse("SKU-3", new BigDecimal("2.00")));
    }

    @Test
    void anUnknownSkuIsNotCachedSoANewProductIsFoundAtOnce() {
        assertThat(service.isProductExists("NEW-1")).isFalse();

        stored(5, "NEW-1", "3.00");

        assertThat(service.isProductExists("new-1")).isTrue();
    }

    @Test
    void aPriceChangeIsSeenImmediately() {
        Product product = stored(1, "SKU-1", "5.50");
        service.getPrices(List.of("SKU-1"));

        service.updateProduct(1L, new ProductUpdateRequest("P1", null, new BigDecimal("4.50")));

        assertThat(product.getPrice()).isEqualByComparingTo("4.50");
        assertThat(service.getPrices(List.of("SKU-1")))
                .containsExactly(new ProductPriceResponse("SKU-1", new BigDecimal("4.50")));
    }

    @Test
    void aDeletedProductDisappearsFromEveryCache() {
        stored(1, "SKU-1", "5.50");
        service.getProductById(1L);
        service.getPrices(List.of("SKU-1"));

        service.deleteProduct(1L);
        db.remove("SKU-1");

        assertThatThrownBy(() -> service.getProductById(1L)).isInstanceOf(NotFoundException.class);
        assertThat(service.getPrices(List.of("SKU-1"))).isEmpty();
    }

    @Test
    void cataloguePagesAreCachedUntilAnyProductChanges() {
        Pageable first = PageRequest.of(0, 20);
        when(repository.findAll(first)).thenAnswer(inv -> new PageImpl<>(List.copyOf(db.values()), first, db.size()));
        when(repository.existsBySkuCode(any())).thenReturn(false);
        when(repository.saveAndFlush(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        service.getProducts(first);
        service.getProducts(first);
        verify(repository, times(1)).findAll(first);
        verify(repository, never()).findAll(PageRequest.of(1, 20));

        service.createProduct(new ProductRequest("New", null, BigDecimal.ONE, 0, "SKU-9"));
        service.getProducts(first);
        verify(repository, times(2)).findAll(first);
    }

    @Test
    void differentPagesAndSortsAreDifferentEntries() {
        Pageable byId = PageRequest.of(0, 20);
        Pageable byPrice = PageRequest.of(0, 20, org.springframework.data.domain.Sort.by("price"));
        when(repository.findAll(any(Pageable.class))).thenAnswer(inv -> new PageImpl<>(List.of(), inv.getArgument(0), 0));

        service.getProducts(byId);
        service.getProducts(byPrice);

        verify(repository).findAll(byId);
        verify(repository).findAll(byPrice);
    }
}
