package com.ecommerce.cartservice.service;

import com.ecommerce.cartservice.client.ProductServiceClient;
import com.ecommerce.cartservice.dto.CartResponse;
import com.ecommerce.cartservice.exception.InvalidCartException;
import com.ecommerce.cartservice.exception.NotFoundException;
import com.ecommerce.cartservice.model.Cart;
import com.ecommerce.cartservice.model.CartItem;
import com.ecommerce.cartservice.repository.CartRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CartService {

    /** Same per-line limit as order-service. */
    public static final int MAX_QUANTITY_PER_ITEM = 100;

    private final CartRepository cartRepository;
    private final ProductServiceClient productServiceClient;

    /** Adds the SKU, or increases its quantity if it is already in the cart. */
    @Transactional
    public CartResponse addItemToCart(String userId, String skuCode, int quantity) {
        String sku = skuCode.trim();
        if (!productServiceClient.isProductValid(sku)) {
            throw new NotFoundException("Product with SKU " + sku + " not found");
        }

        Cart cart = cartRepository.findByUserId(userId)
                .orElseGet(() -> cartRepository.save(Cart.builder().userId(userId).build()));

        CartItem item = cart.getItems().stream()
                .filter(i -> i.getSkuCode().equals(sku))
                .findFirst()
                .orElse(null);
        int current = item != null ? item.getQuantity() : 0;
        // Compare against the remaining headroom instead of adding first, so the sum can never overflow.
        if (quantity < 1 || quantity > MAX_QUANTITY_PER_ITEM - current) {
            throw new InvalidCartException("At most " + MAX_QUANTITY_PER_ITEM + " units per product");
        }
        int newQuantity = current + quantity;

        if (item != null) {
            item.setQuantity(newQuantity);
        } else {
            cart.getItems().add(CartItem.builder().skuCode(sku).quantity(newQuantity).cart(cart).build());
        }
        return CartResponse.from(cart);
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
