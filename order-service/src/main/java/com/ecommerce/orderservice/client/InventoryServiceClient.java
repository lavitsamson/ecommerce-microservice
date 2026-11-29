package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.dto.InventoryResponse;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "inventory-service", fallbackFactory = InventoryServiceClient.Fallback.class)
public interface InventoryServiceClient {

    @GetMapping("/api/inventory")
    List<InventoryResponse> isInStock(@RequestParam("skuCode") List<String> skuCodes);

    /** Used when the call fails or the circuit is open: fails fast (see {@link DownstreamFailure}). */
    @Component
    class Fallback implements FallbackFactory<InventoryServiceClient> {
        @Override
        public InventoryServiceClient create(Throwable cause) {
            return skuCodes -> {
                throw DownstreamFailure.translate("inventory-service", cause);
            };
        }
    }
}
