package com.ecommerce.cartservice.service;

import com.ecommerce.cartservice.client.ProductServiceClient;
import com.ecommerce.cartservice.dto.AddItemsRequest;
import com.ecommerce.cartservice.dto.CartResponse;
import com.ecommerce.cartservice.dto.ProductPriceResponse;
import com.ecommerce.cartservice.exception.InvalidCartException;
import com.ecommerce.cartservice.exception.NotFoundException;
import com.ecommerce.cartservice.model.Cart;
import com.ecommerce.cartservice.model.CartItem;
import com.ecommerce.cartservice.repository.CartRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class CartService {

    /** Same per-line limit as order-service. */
    public static final int MAX_QUANTITY_PER_ITEM = 100;

    /** Lines per bulk add; well under product-service's batch limit of 100 SKUs. */
    public static final int MAX_ITEMS_PER_REQUEST = 50;

    private final CartRepository cartRepository;
    private final ProductServiceClient productServiceClient;

    /** Adds the SKU, or increases its quantity if it is already in the cart. */
    @Transactional
    public CartResponse addItemToCart(String userId, String skuCode, int quantity) {
        String sku = skuCode.trim();
        if (!productServiceClient.isProductValid(sku)) {
            throw new NotFoundException("Product with SKU " + sku + " not found");
        }
        return add(userId, Map.of(sku, quantity));
    }

    /**
     * Adds several SKUs at once, all or nothing. Lines with the same SKU are summed. Every SKU is
     * checked with a single call to product-service, however many lines there are.
     */
    @Transactional
    public CartResponse addItemsToCart(String userId, List<AddItemsRequest.Item> items) {
        Map<String, Integer> requested = new LinkedHashMap<>();
        for (AddItemsRequest.Item item : items) {
            requested.merge(item.skuCode().trim(), item.quantity(), CartService::saturatedSum);
        }

        Set<String> known = productServiceClient.getPrices(List.copyOf(requested.keySet())).stream()
                .map(ProductPriceResponse::skuCode)
                .collect(Collectors.toSet());
        List<String> unknown = requested.keySet().stream().filter(sku -> !known.contains(sku)).toList();
        if (!unknown.isEmpty()) {
            throw new NotFoundException("Products not found: " + String.join(", ", unknown));
        }
        return add(userId, requested);
    }

    /** The SKUs are known to exist. Checks every quantity before changing anything. */
    private CartResponse add(String userId, Map<String, Integer> requested) {
        Cart cart = cartRepository.findByUserId(userId)
                .orElseGet(() -> cartRepository.save(Cart.builder().userId(userId).build()));

        Map<String, CartItem> lines = cart.getItems().stream()
                .collect(Collectors.toMap(CartItem::getSkuCode, i -> i));
        Map<String, Integer> totals = new LinkedHashMap<>();
        requested.forEach((sku, quantity) -> {
            CartItem line = lines.get(sku);
            int current = line != null ? line.getQuantity() : 0;
            // Compare against the remaining headroom instead of adding first, so the sum can never overflow.
            if (quantity < 1 || quantity > MAX_QUANTITY_PER_ITEM - current) {
                throw new InvalidCartException("At most " + MAX_QUANTITY_PER_ITEM + " units per product");
            }
            totals.put(sku, current + quantity);
        });

        totals.forEach((sku, total) -> {
            CartItem line = lines.get(sku);
            if (line != null) {
                line.setQuantity(total);
            } else {
                cart.getItems().add(CartItem.builder().skuCode(sku).quantity(total).cart(cart).build());
            }
        });
        return CartResponse.from(cart);
    }

    /** Sums duplicate lines without wrapping around; anything this large fails the limit check anyway. */
    private static int saturatedSum(int a, int b) {
        return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, (long) a + b));
    }

    /** A user without a cart simply has an empty one. */
    @Transactional(readOnly = true)
    public CartResponse getCart(String userId) {
        return cartRepository.findByUserId(userId)
                .map(CartResponse::from)
                .orElseGet(() -> CartResponse.empty(userId));
    }

    /** Idempotent: removing a SKU that is not in the cart is not an error. */
    @Transactional
    public void removeItemFromCart(String userId, String skuCode) {
        cartRepository.findByUserId(userId)
                .ifPresent(cart -> cart.getItems().removeIf(item -> item.getSkuCode().equals(skuCode.trim())));
    }
}
