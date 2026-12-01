package com.ecommerce.cartservice.repository;

import com.ecommerce.cartservice.model.Cart;
import org.springframework.data.jpa.repository.EntityGraph;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface CartRepository extends JpaRepository<Cart, Long> {

    // Load items in the same query: the cart is serialised after the transaction has closed.
    @EntityGraph(attributePaths = "items")
    Optional<Cart> findByUserId(String userId);

    /**
     * The cart and its lines, locked (SELECT ... FOR UPDATE) until the transaction ends, so changes
     * to one cart take turns: an add and the removal after a checkout cannot overwrite each other.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select c from Cart c left join fetch c.items where c.userId = :userId")
    Optional<Cart> lockByUserId(@Param("userId") String userId);
}
