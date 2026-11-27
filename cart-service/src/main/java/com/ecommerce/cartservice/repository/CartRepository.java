package com.ecommerce.cartservice.repository;

import com.ecommerce.cartservice.model.Cart;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface CartRepository extends JpaRepository<Cart, Long> {

    // Load items in the same query: the cart is serialised after the transaction has closed.
    @EntityGraph(attributePaths = "items")
    Optional<Cart> findByUserId(String userId);
}
