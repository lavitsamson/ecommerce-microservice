package com.ecommerce.orderservice.repository;

import com.ecommerce.orderservice.model.Order;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {

    @EntityGraph(attributePaths = "orderLineItemsList")
    List<Order> findByUserIdOrderByOrderDateDesc(String userId);

    @EntityGraph(attributePaths = "orderLineItemsList")
    Optional<Order> findByOrderNumberAndUserId(String orderNumber, String userId);

    Optional<Order> findByOrderNumber(String orderNumber);
}
