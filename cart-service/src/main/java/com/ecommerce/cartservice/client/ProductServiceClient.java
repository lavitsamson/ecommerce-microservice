package com.ecommerce.cartservice.client;

import com.ecommerce.cartservice.dto.ProductPriceResponse;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "product-service", fallbackFactory = ProductServiceClient.Fallback.class)
public interface ProductServiceClient {

    @GetMapping("/api/products/validate")
    boolean isProductValid(@RequestParam("skuCode") String skuCode);

    /**
     * Batch lookup, one call for many SKUs: {@code ?skuCode=a&skuCode=b}. Unknown SKUs are left
     * out of the answer, so it doubles as a batch existence check.
     */
    @GetMapping("/api/products/prices")
    List<ProductPriceResponse> getPrices(@RequestParam("skuCode") List<String> skuCodes);

    /** Used when the call fails or the circuit is open: fails fast (see {@link DownstreamFailure}). */
    @Component
    class Fallback implements FallbackFactory<ProductServiceClient> {
        @Override
        public ProductServiceClient create(Throwable cause) {
            return new ProductServiceClient() {
                @Override
                public boolean isProductValid(String skuCode) {
                    throw DownstreamFailure.translate("product-service", cause);
                }

                @Override
                public List<ProductPriceResponse> getPrices(List<String> skuCodes) {
                    throw DownstreamFailure.translate("product-service", cause);
                }
            };
        }
    }
}
