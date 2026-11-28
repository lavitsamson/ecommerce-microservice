package com.ecommerce.inventoryservice.repository;

import com.ecommerce.inventoryservice.model.StockReservation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface StockReservationRepository extends JpaRepository<StockReservation, Long> {

    Optional<StockReservation> findByOrderNumber(String orderNumber);
}
