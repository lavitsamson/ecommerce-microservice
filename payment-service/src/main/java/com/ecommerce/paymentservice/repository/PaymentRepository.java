package com.ecommerce.paymentservice.repository;

import com.ecommerce.paymentservice.model.Payment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface PaymentRepository extends JpaRepository<Payment, Long> {

    /** Locked (SELECT ... FOR UPDATE), so a payment request and a cancellation of one order take turns. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.orderNumber = :orderNumber")
    Optional<Payment> lockByOrderNumber(@Param("orderNumber") String orderNumber);

    Optional<Payment> findByOrderNumber(String orderNumber);

    Optional<Payment> findByOrderNumberAndUserId(String orderNumber, String userId);
}
