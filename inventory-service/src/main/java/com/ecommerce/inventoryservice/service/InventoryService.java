package com.ecommerce.inventoryservice.service;

import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.event.StockRejectedEvent;
import com.ecommerce.inventoryservice.event.StockReservedEvent;
import com.ecommerce.inventoryservice.exception.NotFoundException;
import com.ecommerce.inventoryservice.model.Inventory;
import com.ecommerce.inventoryservice.model.StockReservation;
import com.ecommerce.inventoryservice.repository.InventoryRepository;
import com.ecommerce.inventoryservice.repository.StockReservationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class InventoryService {

    private final InventoryRepository repository;
    private final StockReservationRepository reservationRepository;
    private final ApplicationEventPublisher events;

    @Transactional(readOnly = true)
    public InventoryResponse getStock(String skuCode) {
        return repository.findBySkuCode(skuCode)
                .map(i -> InventoryResponse.of(i.getSkuCode(), i.getQuantity()))
                .orElseThrow(() -> new NotFoundException("No inventory for SKU " + skuCode));
    }

    /**
     * Stock for several SKUs in one query. Every requested SKU appears once in the
     * result; unknown SKUs are reported with quantity 0.
     */
    @Transactional(readOnly = true)
    public List<InventoryResponse> getStock(List<String> skuCodes) {
        Map<String, Integer> bySku = repository.findBySkuCodeIn(skuCodes).stream()
                .collect(Collectors.toMap(Inventory::getSkuCode, Inventory::getQuantity, (a, b) -> a));
        return skuCodes.stream()
                .distinct()
                .map(sku -> InventoryResponse.of(sku, bySku.getOrDefault(sku, 0)))
                .toList();
    }

    /** Admin: set the absolute stock level. */
    @Transactional
    public InventoryResponse setQuantity(String skuCode, int quantity) {
        Inventory inventory = repository.lockBySkuCode(skuCode)
                .orElseThrow(() -> new NotFoundException("No inventory for SKU " + skuCode));
        inventory.setQuantity(quantity);
        return InventoryResponse.of(inventory.getSkuCode(), inventory.getQuantity());
    }

    /** Idempotent: a redelivered product-created event does not reset the stock. */
    @Transactional
    public void createIfAbsent(String skuCode, int quantity) {
        if (repository.existsBySkuCode(skuCode)) {
            log.info("Inventory for {} already exists, ignoring duplicate event", skuCode);
            return;
        }
        repository.save(Inventory.builder().skuCode(skuCode).quantity(Math.max(quantity, 0)).build());
        log.info("Inventory created for {} with quantity {}", skuCode, quantity);
    }

    /** Idempotent: deleting an unknown SKU is a no-op. */
    @Transactional
    public void delete(String skuCode) {
        int deleted = repository.deleteBySkuCode(skuCode);
        log.info("Inventory for {} removed ({} row)", skuCode, deleted);
    }

    /**
     * Saga step for a placed order: deduct stock for every line, or for none.
     * <ul>
     *   <li>The affected rows are locked (SELECT ... FOR UPDATE), so concurrent orders cannot
     *       both take the last unit; a check-then-update race is impossible.</li>
     *   <li>The outcome is stored per order number. A redelivered event is not applied twice;
     *       instead the stored outcome is sent again (the first reply may have been lost).</li>
     *   <li>The reply event is sent to Kafka after this transaction commits.</li>
     * </ul>
     */
    @Transactional
    public void reserve(OrderPlacedEvent event) {
        String orderNumber = event.orderNumber();
        StockReservation existing = reservationRepository.findByOrderNumber(orderNumber).orElse(null);
        if (existing != null) {
            log.info("Order {} already processed ({}), re-sending result", orderNumber, existing.getStatus());
            publishResult(existing);
            return;
        }

        String rejection = null;
        // TreeMap: one entry per SKU (duplicate lines summed), iterated in SKU order.
        Map<String, Integer> requested = new TreeMap<>();
        if (event.items() == null || event.items().isEmpty()) {
            rejection = "Order has no items";
        } else {
            for (OrderPlacedEvent.Item item : event.items()) {
                if (item.skuCode() == null || item.quantity() == null || item.quantity() < 1) {
                    rejection = "Invalid order line";
                    break;
                }
                requested.merge(item.skuCode(), item.quantity(), Integer::sum);
            }
        }

        if (rejection == null) {
            Map<String, Inventory> locked = repository.lockBySkuCodes(requested.keySet()).stream()
                    .collect(Collectors.toMap(Inventory::getSkuCode, Function.identity()));
            for (Map.Entry<String, Integer> line : requested.entrySet()) {
                Inventory row = locked.get(line.getKey());
                if (row == null) {
                    rejection = "Unknown SKU " + line.getKey();
                    break;
                }
                if (row.getQuantity() < line.getValue()) {
                    rejection = "Insufficient stock for " + line.getKey();
                    break;
                }
            }
            if (rejection == null) {
                // All lines can be served: deduct (flushed on commit, rows are still locked).
                requested.forEach((sku, qty) -> {
                    Inventory row = locked.get(sku);
                    row.setQuantity(row.getQuantity() - qty);
                });
            }
        }

        StockReservation reservation = reservationRepository.save(StockReservation.builder()
                .orderNumber(orderNumber)
                .status(rejection == null ? StockReservation.Status.RESERVED : StockReservation.Status.REJECTED)
                .reason(rejection)
                .createdAt(Instant.now())
                .build());
        log.info("Order {}: {}{}", orderNumber, reservation.getStatus(), rejection != null ? " (" + rejection + ")" : "");
        publishResult(reservation);
    }

    private void publishResult(StockReservation reservation) {
        if (reservation.getStatus() == StockReservation.Status.RESERVED) {
            events.publishEvent(new StockReservedEvent(reservation.getOrderNumber()));
        } else {
            events.publishEvent(new StockRejectedEvent(reservation.getOrderNumber(), reservation.getReason()));
        }
    }
}
