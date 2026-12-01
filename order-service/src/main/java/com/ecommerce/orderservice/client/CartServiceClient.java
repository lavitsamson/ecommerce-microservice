package com.ecommerce.orderservice.client;

import com.ecommerce.orderservice.dto.CartResponse;
import org.springframework.cloud.openfeign.FallbackFactory;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * The caller's cart. cart-service identifies the user by the token, which {@link AuthorizationRelay}
 * forwards, so there is no user parameter: nobody can read someone else's cart through this call.
 */
@FeignClient(name = "cart-service", fallbackFactory = CartServiceClient.Fallback.class)
public interface CartServiceClient {

    @GetMapping("/api/cart")
    CartResponse getCart();

    /** Used when the call fails or the circuit is open: fails fast (see {@link DownstreamFailure}). */
    @Component
    class Fallback implements FallbackFactory<CartServiceClient> {
        @Override
        public CartServiceClient create(Throwable cause) {
            return () -> {
                throw DownstreamFailure.translate("cart-service", cause);
            };
        }
    }
}
