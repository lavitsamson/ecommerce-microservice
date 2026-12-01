package com.ecommerce.productservice.dto;

import org.springframework.data.domain.Page;

import java.util.List;

/**
 * One page of a list. A fixed shape of our own, because Spring Data does not guarantee a stable
 * JSON form for {@link Page}. {@code page} is zero-based.
 */
public record PageResponse<T>(List<T> content, int page, int size, long totalElements, int totalPages) {

    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(page.getContent(), page.getNumber(), page.getSize(),
                page.getTotalElements(), page.getTotalPages());
    }
}
