package com.ecommerce.cartservice.service;

import com.ecommerce.cartservice.event.OrderPlacedEvent;
import com.ecommerce.cartservice.model.CartCheckout;
import com.ecommerce.cartservice.repository.CartCheckoutRepository;
import lombok.extern.slf4j.Slf4j;
import java.time.Instant;
import com.ecommerce.cartservice.client.ProductServiceClient;
import com.ecommerce.cartservice.dto.AddItemsRequest;
import com.ecommerce.cartservice.dto.CartResponse;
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
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class CartService {

    /** Same per-line limit as order-service. */
    public static final int MAX_QUANTITY_PER_ITEM = 100;

    /**
     * The characters product-service allows in a SKU (surrounding spaces are trimmed). Checked on
     * input so that only plain ASCII reaches MySQL, whose default collation also ignores accents.
     */
    public static final String SKU_PATTERN = "\\s*[A-Za-z0-9._-]+\\s*";
    public static final String SKU_MESSAGE = "may only contain letters, digits, dot, underscore and hyphen";

    /** Lines per bulk add; well under product-service's batch limit of 100 SKUs. */
    public static final int MAX_ITEMS_PER_REQUEST = 50;

    private final CartRepository cartRepository;
    private final CartCheckoutRepository checkoutRepository;
    private final ProductServiceClient productServiceClient;

    /** Adds the SKU, or increases its quantity if it is already in the cart. */
    @Transactional
    public CartResponse addItemToCart(String userId, String skuCode, int quantity) {
        return addItemsToCart(userId, List.of(new AddItemsRequest.Item(skuCode, quantity)));
    }

    /**
     * Adds several SKUs at once, all or nothing. Lines with the same SKU are summed. Every SKU is
     * checked with a single call to product-service, however many lines there are.
     * <p>
     * SKUs are matched without regard to case, as the databases do, and stored in the product's
     * own spelling: adding {@code sku-1} puts {@code SKU-1} in the cart.
     */
    @Transactional
    public CartResponse addItemsToCart(String userId, List<AddItemsRequest.Item> items) {
        List<String> skus = items.stream().map(i -> i.skuCode().trim()).distinct().toList();
        Map<String, String> canonical = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        productServiceClient.getPrices(skus).forEach(p -> canonical.putIfAbsent(p.skuCode(), p.skuCode()));

        List<String> unknown = skus.stream().filter(sku -> !canonical.containsKey(sku)).toList();
        if (!unknown.isEmpty()) {
            throw new NotFoundException("Products not found: " + String.join(", ", unknown));
        }

        Map<String, Integer> requested = new LinkedHashMap<>();
        for (AddItemsRequest.Item item : items) {
            requested.merge(canonical.get(item.skuCode().trim()), item.quantity(), CartService::saturatedSum);
        }
        return add(userId, requested);
    }

    /** The SKUs exist and are in the product's spelling. Checks every quantity before changing anything. */
    private CartResponse add(String userId, Map<String, Integer> requested) {
        Cart cart = cartRepository.lockByUserId(userId)
                .orElseGet(() -> cartRepository.save(Cart.builder().userId(userId).build()));

        Map<String, CartItem> lines = cart.getItems().stream()
                .collect(Collectors.toMap(CartItem::getSkuCode, i -> i, (a, b) -> a,
                        () -> new TreeMap<>(String.CASE_INSENSITIVE_ORDER)));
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
                line.setSkuCode(sku); // a line added before SKUs were normalised may have another spelling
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

    /**
     * After a checkout: removes the ordered quantities from the user's cart, once per order.
     * <ul>
     *   <li>Each line loses the quantity that was ordered and disappears when nothing is left, so
     *       items added after the checkout stay in the cart.</li>
     *   <li>The order number is recorded; a redelivered event changes nothing.</li>
     *   <li>SKUs match without regard to case, like everywhere else.</li>
     * </ul>
     */
    @Transactional
    public void removeOrderedItems(OrderPlacedEvent order) {
        if (checkoutRepository.existsByOrderNumber(order.orderNumber())) {
            log.info("Order {} already removed from the cart, ignoring the duplicate", order.orderNumber());
            return;
        }
        cartRepository.lockByUserId(order.userId()).ifPresent(cart -> {
            Map<String, Integer> ordered = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            if (order.items() != null) {
                order.items().stream()
                        .filter(i -> i.skuCode() != null && i.quantity() != null && i.quantity() > 0)
                        .forEach(i -> ordered.merge(i.skuCode(), i.quantity(), Integer::sum));
            }
            cart.getItems().removeIf(line -> {
                Integer quantity = ordered.get(line.getSkuCode());
                if (quantity == null) {
                    return false;
                }
                line.setQuantity(line.getQuantity() - quantity);
                return line.getQuantity() <= 0;
            });
        });
        checkoutRepository.save(CartCheckout.builder()
                .orderNumber(order.orderNumber())
                .userId(order.userId())
                .processedAt(Instant.now())
                .build());
    }

    /** Idempotent: removing a SKU that is not in the cart is not an error. Any spelling matches. */
    @Transactional
    public void removeItemFromCart(String userId, String skuCode) {
        cartRepository.findByUserId(userId)
                .ifPresent(cart -> cart.getItems().removeIf(item -> item.getSkuCode().equalsIgnoreCase(skuCode.trim())));
    }
}
