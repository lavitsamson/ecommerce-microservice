package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.dto.ProductPriceResponse;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@FeignClient(name = "product-service")
public interface ProductServiceClient {

    @GetMapping("/api/products/prices")
    List<ProductPriceResponse> getPrices(@RequestParam("skuCode") List<String> skuCodes);
}
