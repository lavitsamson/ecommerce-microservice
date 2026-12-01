package com.ecommerce.orderservice.repository;

import com.ecommerce.orderservice.model.Order;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface OrderRepository extends JpaRepository<Order, Long> {

    @EntityGraph(attributePaths = "orderLineItemsList")
    List<Order> findByUserIdOrderByOrderDateDesc(String userId);

    @EntityGraph(attributePaths = "orderLineItemsList")
    Optional<Order> findByOrderNumberAndUserId(String orderNumber, String userId);

    Optional<Order> findByOrderNumber(String orderNumber);

    /** SELECT ... FOR UPDATE: status changes (saga reply, customer cancellation) take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.orderNumber = :orderNumber")
    Optional<Order> lockByOrderNumber(@Param("orderNumber") String orderNumber);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Order o where o.orderNumber = :orderNumber and o.userId = :userId")
    Optional<Order> lockByOrderNumberAndUserId(@Param("orderNumber") String orderNumber, @Param("userId") String userId);
}
