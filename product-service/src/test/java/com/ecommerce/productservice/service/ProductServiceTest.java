package com.ecommerce.productservice.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.springframework.cache.CacheManager;
import org.springframework.cache.support.NoOpCacheManager;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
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

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository repository;
    @Mock
    private Outbox outbox;
    /** No caching here; the caches are tested in ProductCachingTest. */
    @Spy
    private CacheManager caches = new NoOpCacheManager();
    @InjectMocks
    private ProductService service;

    private static Product product(long id, String sku, String price) {
        return Product.builder().id(id).name("Phone").description("A phone").price(new BigDecimal(price)).skuCode(sku).build();
    }

    @Test
    void createStoresTrimmedValuesAndAnnouncesInitialStock() {
        when(repository.existsBySkuCode("SKU-1")).thenReturn(false);
        when(repository.saveAndFlush(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(10L);
            return p;
        });

        ProductResponse response = service.createProduct(
                new ProductRequest("  Phone ", "A phone", new BigDecimal("199.99"), 25, " SKU-1 "));

        assertThat(response).isEqualTo(new ProductResponse(10L, "Phone", "A phone", new BigDecimal("199.99"), "SKU-1"));
        verify(outbox).add("product-events", "SKU-1", "productCreated", new ProductCreatedEvent("SKU-1", 25));
    }

    @Test
    void createWithoutInitialStockAnnouncesZero() {
        when(repository.existsBySkuCode("SKU-1")).thenReturn(false);
        when(repository.saveAndFlush(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        service.createProduct(new ProductRequest("Phone", null, BigDecimal.TEN, null, "SKU-1"));

        verify(outbox).add("product-events", "SKU-1", "productCreated", new ProductCreatedEvent("SKU-1", 0));
    }

    @Test
    void duplicateSkuIsAConflictAndNothingIsAnnounced() {
        when(repository.existsBySkuCode("SKU-1")).thenReturn(true);

        assertThatThrownBy(() -> service.createProduct(new ProductRequest("Phone", null, BigDecimal.TEN, 1, "SKU-1")))
                .isInstanceOf(ConflictException.class);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void updateChangesCatalogueDataOnly() {
        Product existing = product(10L, "SKU-1", "199.99");
        when(repository.findById(10L)).thenReturn(Optional.of(existing));

        ProductResponse response = service.updateProduct(10L,
                new ProductUpdateRequest(" New name ", "New text", new BigDecimal("149.00")));

        assertThat(response).isEqualTo(new ProductResponse(10L, "New name", "New text", new BigDecimal("149.00"), "SKU-1"));
        verifyNoInteractions(outbox);
    }

    @Test
    void updateOfUnknownProductIsNotFound() {
        when(repository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateProduct(99L, new ProductUpdateRequest("x", null, BigDecimal.ONE)))
                .isInstanceOf(NotFoundException.class);
    }

    @Test
    void deleteRemovesAndAnnounces() {
        Product existing = product(10L, "SKU-1", "1.00");
        when(repository.findById(10L)).thenReturn(Optional.of(existing));

        service.deleteProduct(10L);

        verify(repository).delete(existing);
        verify(outbox).add("product-events", "SKU-1", "productDeleted", new ProductDeletedEvent("SKU-1"));
    }

    @Test
    void deleteOfUnknownProductIsNotFoundAndNothingIsAnnounced() {
        when(repository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deleteProduct(99L)).isInstanceOf(NotFoundException.class);
        verifyNoInteractions(outbox);
    }

    @Test
    void readers() {
        Product p = product(10L, "SKU-1", "5.50");
        PageRequest firstPage = PageRequest.of(0, 20, Sort.by("id"));
        when(repository.findAll(firstPage)).thenReturn(new PageImpl<>(List.of(p), firstPage, 41));
        when(repository.findById(10L)).thenReturn(Optional.of(p));
        when(repository.findBySkuCodeIn(List.of("SKU-1"))).thenReturn(List.of(p));
        when(repository.findBySkuCodeIn(List.of("NOPE"))).thenReturn(List.of());

        assertThat(service.getProducts(firstPage))
                .isEqualTo(new PageResponse<>(List.of(ProductResponse.from(p)), 0, 20, 41, 3));
        assertThat(service.getProductById(10L)).isEqualTo(ProductResponse.from(p));
        assertThat(service.isProductExists("SKU-1")).isTrue();
        assertThat(service.isProductExists("NOPE")).isFalse();
    }

    @Test
    void getByUnknownIdIsNotFound() {
        when(repository.findById(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.getProductById(99L)).isInstanceOf(NotFoundException.class);
    }

    @Test
    void pricesOmitUnknownSkus() {
        when(repository.findBySkuCodeIn(List.of("SKU-1", "NOPE"))).thenReturn(List.of(product(1L, "SKU-1", "5.50")));

        assertThat(service.getPrices(List.of("SKU-1", "NOPE")))
                .containsExactly(new ProductPriceResponse("SKU-1", new BigDecimal("5.50")));
    }

    @Test
    void createPassesTheTrimmedSkuToTheRepository() {
        when(repository.existsBySkuCode("SKU-1")).thenReturn(false);
        when(repository.saveAndFlush(any(Product.class))).thenAnswer(inv -> inv.getArgument(0));

        service.createProduct(new ProductRequest("Phone", null, BigDecimal.TEN, 1, "\tSKU-1\n"));

        ArgumentCaptor<Product> captor = ArgumentCaptor.forClass(Product.class);
        verify(repository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getSkuCode()).isEqualTo("SKU-1");
    }
}
