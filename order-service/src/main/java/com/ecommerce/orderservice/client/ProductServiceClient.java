package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.dto.ProductPriceResponse;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "product-service", fallbackFactory = ProductServiceClient.Fallback.class)
public interface ProductServiceClient {

    @GetMapping("/api/products/prices")
    List<ProductPriceResponse> getPrices(@RequestParam("skuCode") List<String> skuCodes);

    /** Used when the call fails or the circuit is open: fails fast (see {@link DownstreamFailure}). */
    @Component
    class Fallback implements FallbackFactory<ProductServiceClient> {
        @Override
        public ProductServiceClient create(Throwable cause) {
            return skuCodes -> {
                throw DownstreamFailure.translate("product-service", cause);
            };
        }
    }
}
