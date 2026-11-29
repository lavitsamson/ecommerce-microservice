package com.ecommerce.cartservice.client;

import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

@FeignClient(name = "product-service", fallbackFactory = ProductServiceClient.Fallback.class)
public interface ProductServiceClient {

    @GetMapping("/api/products/validate")
    boolean isProductValid(@RequestParam("skuCode") String skuCode);

    /** Used when the call fails or the circuit is open: fails fast (see {@link DownstreamFailure}). */
    @Component
    class Fallback implements FallbackFactory<ProductServiceClient> {
        @Override
        public ProductServiceClient create(Throwable cause) {
            return skuCode -> {
                throw DownstreamFailure.translate("product-service", cause);
            };
        }
    }
}
