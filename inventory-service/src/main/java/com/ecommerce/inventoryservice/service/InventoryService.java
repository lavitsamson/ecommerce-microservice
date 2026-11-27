package com.ecommerce.inventoryservice.service;

import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.model.Inventory;
import com.ecommerce.inventoryservice.repository.InventoryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class InventoryService {

    private final InventoryRepository repository;

    public InventoryService(InventoryRepository repository) {
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    public boolean isInStock(String skuCode) {
        return repository.findBySkuCode(skuCode)
                .map(InventoryService::hasStock)
                .orElse(false);
    }

    /**
     * Stock status for several SKUs in one query. Every requested SKU appears in the
     * result; unknown SKUs are reported as out of stock.
     */
    @Transactional(readOnly = true)
    public List<InventoryResponse> isInStock(List<String> skuCodes) {
        Map<String, Inventory> bySku = repository.findBySkuCodeIn(skuCodes).stream()
                .collect(Collectors.toMap(Inventory::getSkuCode, Function.identity(), (a, b) -> a));

        return skuCodes.stream()
                .distinct()
                .map(sku -> new InventoryResponse(sku, bySku.containsKey(sku) && hasStock(bySku.get(sku))))
                .toList();
    }

    private static boolean hasStock(Inventory inventory) {
        return inventory.getQuantity() != null && inventory.getQuantity() > 0;
    }
}
