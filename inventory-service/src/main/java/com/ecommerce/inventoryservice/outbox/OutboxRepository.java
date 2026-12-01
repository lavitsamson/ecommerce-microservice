package com.ecommerce.inventoryservice.outbox;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;

import java.util.List;

public interface OutboxRepository extends JpaRepository<OutboxEvent, Long> {

    /**
     * The oldest pending messages, locked (SELECT ... FOR UPDATE) until the relay's transaction ends,
     * so a second instance waits instead of sending the same rows in a different order.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<OutboxEvent> findTop100ByOrderByIdAsc();
}
