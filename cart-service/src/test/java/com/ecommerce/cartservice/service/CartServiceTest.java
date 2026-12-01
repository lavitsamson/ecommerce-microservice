package com.ecommerce.cartservice.service;

import com.ecommerce.cartservice.event.OrderPlacedEvent;
import com.ecommerce.cartservice.model.CartCheckout;
import com.ecommerce.cartservice.repository.CartCheckoutRepository;
import com.ecommerce.cartservice.client.ProductServiceClient;
import com.ecommerce.cartservice.dto.AddItemsRequest;
import com.ecommerce.cartservice.dto.CartResponse;
import com.ecommerce.cartservice.dto.ProductPriceResponse;
import com.ecommerce.cartservice.exception.InvalidCartException;
import com.ecommerce.cartservice.exception.NotFoundException;
import com.ecommerce.cartservice.model.Cart;
import com.ecommerce.cartservice.model.CartItem;
import com.ecommerce.cartservice.repository.CartRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CartServiceTest {

    private static final String USER = "42";

    @Mock
    private CartRepository cartRepository;
    @Mock
    private CartCheckoutRepository checkoutRepository;
    @Mock
    private ProductServiceClient productServiceClient;
    @InjectMocks
    private CartService cartService;

    private static AddItemsRequest.Item line(String sku, int quantity) {
        return new AddItemsRequest.Item(sku, quantity);
    }

    private static ProductPriceResponse product(String sku) {
        return new ProductPriceResponse(sku, BigDecimal.TEN);
    }

    private static Cart cartWith(String sku, int quantity) {
        Cart cart = Cart.builder().id(1L).userId(USER).items(new ArrayList<>()).build();
        cart.getItems().add(CartItem.builder().skuCode(sku).quantity(quantity).cart(cart).build());
        return cart;
    }

    @Test
    void firstAddCreatesTheCart() {
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.empty());
        when(cartRepository.save(any(Cart.class))).thenAnswer(inv -> inv.getArgument(0));

        CartResponse response = cartService.addItemToCart(USER, " SKU-1 ", 2);

        ArgumentCaptor<Cart> saved = ArgumentCaptor.forClass(Cart.class);
        verify(cartRepository).save(saved.capture());
        assertThat(saved.getValue().getUserId()).isEqualTo(USER);
        assertThat(response.userId()).isEqualTo(USER);
        assertThat(response.items()).containsExactly(new CartResponse.Item("SKU-1", 2));
    }

    @Test
    void addingTheSameSkuAgainIncreasesTheQuantity() {
        Cart cart = cartWith("SKU-1", 3);
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        CartResponse response = cartService.addItemToCart(USER, "SKU-1", 4);

        assertThat(response.items()).containsExactly(new CartResponse.Item("SKU-1", 7));
        assertThat(cart.getItems()).hasSize(1);
        verify(cartRepository, never()).save(any());
    }

    @Test
    void differentSkusGetTheirOwnLines() {
        Cart cart = cartWith("SKU-1", 1);
        when(productServiceClient.getPrices(List.of("SKU-2"))).thenReturn(List.of(product("SKU-2")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        CartResponse response = cartService.addItemToCart(USER, "SKU-2", 5);

        assertThat(response.items()).containsExactly(
                new CartResponse.Item("SKU-1", 1), new CartResponse.Item("SKU-2", 5));
    }

    @Test
    void unknownProductIsNotFoundAndTheCartIsUntouched() {
        when(productServiceClient.getPrices(List.of("NOPE"))).thenReturn(List.of());

        assertThatThrownBy(() -> cartService.addItemToCart(USER, "NOPE", 1))
                .isInstanceOf(NotFoundException.class)
                .hasMessageContaining("NOPE");
        verify(cartRepository, never()).lockByUserId(any());
    }

    @Test
    void quantityLimitAppliesToTheTotalForTheSku() {
        Cart cart = cartWith("SKU-1", 95);
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        assertThatThrownBy(() -> cartService.addItemToCart(USER, "SKU-1", 6))
                .isInstanceOf(InvalidCartException.class);
        assertThat(cart.getItems().get(0).getQuantity()).isEqualTo(95);

        // Exactly up to the limit is fine.
        assertThat(cartService.addItemToCart(USER, "SKU-1", 5).items())
                .containsExactly(new CartResponse.Item("SKU-1", CartService.MAX_QUANTITY_PER_ITEM));
    }

    @Test
    void hugeQuantityCannotOverflowPastTheLimit() {
        Cart cart = cartWith("SKU-1", 50);
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        assertThatThrownBy(() -> cartService.addItemToCart(USER, "SKU-1", Integer.MAX_VALUE))
                .isInstanceOf(InvalidCartException.class);
        assertThat(cart.getItems().get(0).getQuantity()).isEqualTo(50);
    }

    @Test
    void zeroOrNegativeQuantityIsRejected() {
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cartWith("SKU-1", 5)));

        assertThatThrownBy(() -> cartService.addItemToCart(USER, "SKU-1", 0)).isInstanceOf(InvalidCartException.class);
        assertThatThrownBy(() -> cartService.addItemToCart(USER, "SKU-1", -3)).isInstanceOf(InvalidCartException.class);
    }

    @Test
    void bulkAddChecksAllSkusInOneCallAndMergesDuplicates() {
        Cart cart = cartWith("SKU-1", 3);
        when(productServiceClient.getPrices(List.of("SKU-1", "SKU-2")))
                .thenReturn(List.of(product("SKU-2"), product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        CartResponse response = cartService.addItemsToCart(USER,
                List.of(line(" SKU-1 ", 2), line("SKU-2", 4), line("SKU-1", 1)));

        assertThat(response.items()).containsExactly(
                new CartResponse.Item("SKU-1", 6), new CartResponse.Item("SKU-2", 4));
        verify(productServiceClient, times(1)).getPrices(any());
    }

    @Test
    void bulkAddCreatesTheCartIfNeeded() {
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.empty());
        when(cartRepository.save(any(Cart.class))).thenAnswer(inv -> inv.getArgument(0));

        assertThat(cartService.addItemsToCart(USER, List.of(line("SKU-1", 2))).items())
                .containsExactly(new CartResponse.Item("SKU-1", 2));
    }

    @Test
    void bulkAddWithAnUnknownSkuNamesItAndChangesNothing() {
        when(productServiceClient.getPrices(List.of("SKU-1", "NOPE", "GONE")))
                .thenReturn(List.of(product("SKU-1")));

        assertThatThrownBy(() -> cartService.addItemsToCart(USER,
                List.of(line("SKU-1", 1), line("NOPE", 1), line("GONE", 1))))
                .isInstanceOf(NotFoundException.class)
                .hasMessage("Products not found: NOPE, GONE");
        verify(cartRepository, never()).lockByUserId(any());
    }

    @Test
    void bulkAddIsAllOrNothingWhenOneLineExceedsTheLimit() {
        Cart cart = cartWith("SKU-2", 99);
        when(productServiceClient.getPrices(List.of("SKU-1", "SKU-2")))
                .thenReturn(List.of(product("SKU-1"), product("SKU-2")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        assertThatThrownBy(() -> cartService.addItemsToCart(USER, List.of(line("SKU-1", 5), line("SKU-2", 2))))
                .isInstanceOf(InvalidCartException.class);
        assertThat(cart.getItems()).extracting(CartItem::getSkuCode).containsExactly("SKU-2");
        assertThat(cart.getItems().get(0).getQuantity()).isEqualTo(99);
    }

    @Test
    void duplicateLinesCountTogetherTowardsTheLimitWithoutOverflow() {
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cartWith("OTHER", 1)));

        assertThatThrownBy(() -> cartService.addItemsToCart(USER, List.of(line("SKU-1", 60), line("SKU-1", 41))))
                .isInstanceOf(InvalidCartException.class);
        assertThatThrownBy(() -> cartService.addItemsToCart(USER,
                List.of(line("SKU-1", Integer.MAX_VALUE), line("SKU-1", Integer.MAX_VALUE))))
                .isInstanceOf(InvalidCartException.class);
    }

    @Test
    void skuInAnotherCaseIsStoredInTheProductsSpelling() {
        when(productServiceClient.getPrices(List.of("sku-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cartWith("OTHER", 1)));

        assertThat(cartService.addItemToCart(USER, "sku-1", 2).items())
                .containsExactly(new CartResponse.Item("OTHER", 1), new CartResponse.Item("SKU-1", 2));
    }

    @Test
    void caseVariantsInOneRequestBecomeOneLine() {
        when(productServiceClient.getPrices(List.of("SKU-1", "sku-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cartWith("OTHER", 1)));

        assertThat(cartService.addItemsToCart(USER, List.of(line("SKU-1", 2), line("sku-1", 3))).items())
                .containsExactly(new CartResponse.Item("OTHER", 1), new CartResponse.Item("SKU-1", 5));
    }

    @Test
    void lineStoredInAnotherSpellingIsMergedAndRenamed() {
        Cart cart = cartWith("sku-1", 2); // added before SKUs were normalised
        when(productServiceClient.getPrices(List.of("SKU-1"))).thenReturn(List.of(product("SKU-1")));
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        assertThat(cartService.addItemToCart(USER, "SKU-1", 1).items())
                .containsExactly(new CartResponse.Item("SKU-1", 3));
        assertThat(cart.getItems()).hasSize(1);
    }

    @Test
    void removeMatchesAnySpelling() {
        Cart cart = cartWith("SKU-1", 2);
        when(cartRepository.findByUserId(USER)).thenReturn(Optional.of(cart));

        cartService.removeItemFromCart(USER, "sku-1");

        assertThat(cart.getItems()).isEmpty();
    }

    @Test
    void userWithoutACartHasAnEmptyOne() {
        when(cartRepository.findByUserId(USER)).thenReturn(Optional.empty());

        assertThat(cartService.getCart(USER)).isEqualTo(new CartResponse(USER, List.of()));
    }

    @Test
    void getCartReturnsItsItems() {
        when(cartRepository.findByUserId(USER)).thenReturn(Optional.of(cartWith("SKU-1", 2)));

        assertThat(cartService.getCart(USER).items()).containsExactly(new CartResponse.Item("SKU-1", 2));
    }

    @Test
    void removeDeletesOnlyThatSku() {
        Cart cart = cartWith("SKU-1", 2);
        cart.getItems().add(CartItem.builder().skuCode("SKU-2").quantity(1).cart(cart).build());
        when(cartRepository.findByUserId(USER)).thenReturn(Optional.of(cart));

        cartService.removeItemFromCart(USER, " SKU-1 ");

        assertThat(cart.getItems()).extracting(CartItem::getSkuCode).containsExactly("SKU-2");
    }

    @Test
    void removeIsIdempotent() {
        when(cartRepository.findByUserId(USER)).thenReturn(Optional.empty());
        cartService.removeItemFromCart(USER, "SKU-1"); // no cart: no error

        Cart cart = cartWith("SKU-1", 2);
        when(cartRepository.findByUserId(USER)).thenReturn(Optional.of(cart));
        cartService.removeItemFromCart(USER, "SKU-9"); // not in the cart: no error
        assertThat(cart.getItems()).hasSize(1);
    }

    // ---- after a checkout ----------------------------------------------------------------------

    private static OrderPlacedEvent checkout(String orderNumber, Object... skuAndQty) {
        List<OrderPlacedEvent.Item> items = new ArrayList<>();
        for (int i = 0; i < skuAndQty.length; i += 2) {
            items.add(new OrderPlacedEvent.Item((String) skuAndQty[i], (Integer) skuAndQty[i + 1]));
        }
        return new OrderPlacedEvent(orderNumber, items, USER, true);
    }

    @Test
    void orderedQuantitiesLeaveTheCartAndLaterAdditionsStay() {
        Cart cart = cartWith("SKU-1", 3);
        cart.getItems().add(CartItem.builder().skuCode("SKU-2").quantity(1).cart(cart).build());
        cart.getItems().add(CartItem.builder().skuCode("SKU-3").quantity(2).cart(cart).build());
        when(checkoutRepository.existsByOrderNumber("o-1")).thenReturn(false);
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        // SKU-1: 3 in the cart, 2 ordered (1 was added after the checkout); SKU-2 fully ordered,
        // in another spelling; SKU-3 not ordered at all.
        cartService.removeOrderedItems(checkout("o-1", "SKU-1", 2, "sku-2", 1));

        assertThat(cart.getItems()).extracting(CartItem::getSkuCode, CartItem::getQuantity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("SKU-1", 1), org.assertj.core.groups.Tuple.tuple("SKU-3", 2));
        ArgumentCaptor<CartCheckout> recorded = ArgumentCaptor.forClass(CartCheckout.class);
        verify(checkoutRepository).save(recorded.capture());
        assertThat(recorded.getValue().getOrderNumber()).isEqualTo("o-1");
        assertThat(recorded.getValue().getUserId()).isEqualTo(USER);
    }

    @Test
    void aLineRemovedMeanwhileIsNoProblem() {
        Cart cart = cartWith("SKU-1", 1);
        when(checkoutRepository.existsByOrderNumber("o-1")).thenReturn(false);
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.of(cart));

        cartService.removeOrderedItems(checkout("o-1", "SKU-1", 5, "GONE", 1));

        assertThat(cart.getItems()).isEmpty();
    }

    @Test
    void aRedeliveredOrderChangesNothing() {
        when(checkoutRepository.existsByOrderNumber("o-1")).thenReturn(true);

        cartService.removeOrderedItems(checkout("o-1", "SKU-1", 1));

        verify(cartRepository, never()).lockByUserId(any());
        verify(checkoutRepository, never()).save(any());
    }

    @Test
    void aUserWithoutACartIsStillRecorded() {
        when(checkoutRepository.existsByOrderNumber("o-1")).thenReturn(false);
        when(cartRepository.lockByUserId(USER)).thenReturn(Optional.empty());

        cartService.removeOrderedItems(checkout("o-1", "SKU-1", 1));

        verify(checkoutRepository).save(any(CartCheckout.class));
    }
}
