package com.ecommerce.cartservice.repository;

import com.ecommerce.cartservice.model.CartCheckout;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CartCheckoutRepository extends JpaRepository<CartCheckout, Long> {

    boolean existsByOrderNumber(String orderNumber);
}
