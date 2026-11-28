package com.ecommerce.inventoryservice.repository;

import com.ecommerce.inventoryservice.model.Inventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    Optional<Inventory> findBySkuCode(String skuCode);

    List<Inventory> findBySkuCodeIn(Collection<String> skuCodes);

    boolean existsBySkuCode(String skuCode);

    /**
     * SELECT ... FOR UPDATE on the given SKUs, in a fixed order (by SKU) so that two
     * concurrent reservations always lock rows in the same order and cannot deadlock.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.skuCode in :skuCodes order by i.skuCode")
    List<Inventory> lockBySkuCodes(@Param("skuCodes") Collection<String> skuCodes);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.skuCode = :skuCode")
    Optional<Inventory> lockBySkuCode(@Param("skuCode") String skuCode);

    @Modifying
    @Query("delete from Inventory i where i.skuCode = :skuCode")
    int deleteBySkuCode(@Param("skuCode") String skuCode);
}
