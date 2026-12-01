package com.ecommerce.inventoryservice.service;

import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.event.OrderCancelledEvent;
import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.event.StockRejectedEvent;
import com.ecommerce.inventoryservice.event.StockReservedEvent;
import com.ecommerce.inventoryservice.exception.NotFoundException;
import com.ecommerce.inventoryservice.kafka.KafkaTopics;
import com.ecommerce.inventoryservice.model.Inventory;
import com.ecommerce.inventoryservice.model.StockReservation;
import com.ecommerce.inventoryservice.outbox.Outbox;
import com.ecommerce.inventoryservice.repository.InventoryRepository;
import com.ecommerce.inventoryservice.repository.StockReservationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
@RequiredArgsConstructor
@Slf4j
public class InventoryService {

    static final String ORDER_CANCELLED = "Order cancelled";

    private final InventoryRepository repository;
    private final StockReservationRepository reservationRepository;
    private final Outbox outbox;

    @Transactional(readOnly = true)
    public InventoryResponse getStock(String skuCode) {
        return repository.findBySkuCode(skuCode)
                .map(i -> InventoryResponse.of(i.getSkuCode(), i.getQuantity()))
                .orElseThrow(() -> new NotFoundException("No inventory for SKU " + skuCode));
    }

    /**
     * Stock for several SKUs in one query. Every requested SKU appears once in the result, in the
     * stored spelling (SKUs match without regard to case, as in MySQL); unknown SKUs are reported
     * as requested, with quantity 0.
     */
    @Transactional(readOnly = true)
    public List<InventoryResponse> getStock(List<String> skuCodes) {
        Map<String, Inventory> bySku = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        repository.findBySkuCodeIn(skuCodes).forEach(row -> bySku.putIfAbsent(row.getSkuCode(), row));
        return skuCodes.stream()
                .map(sku -> {
                    Inventory row = bySku.get(sku);
                    return row != null ? InventoryResponse.of(row.getSkuCode(), row.getQuantity()) : InventoryResponse.of(sku, 0);
                })
                .distinct()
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
     *   <li>The reply is stored in the outbox in this transaction and sent to Kafka by the relay.</li>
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
        // One entry per SKU, whatever its spelling (duplicate lines summed), iterated in SKU order.
        // Case-insensitive like MySQL: otherwise "A-1" and "a-1" would each pass the stock check
        // against the same row and both be deducted.
        Map<String, Integer> requested = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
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
            Map<String, Inventory> locked = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
            repository.lockBySkuCodes(requested.keySet()).forEach(row -> locked.putIfAbsent(row.getSkuCode(), row));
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

    /**
     * The customer cancelled the order: put back the stock its reservation deducted, once.
     * <ul>
     *   <li>RESERVED: every line is added back (rows locked as in {@link #reserve}) and the
     *       reservation becomes RELEASED, so a redelivered cancellation changes nothing.</li>
     *   <li>REJECTED or RELEASED: nothing was deducted, or it was already put back.</li>
     *   <li>No reservation yet: cannot happen in order (placement and cancellation share a
     *       partition), but if it does, a REJECTED reservation is recorded so that a late
     *       order-placed event does not deduct stock for a cancelled order.</li>
     * </ul>
     * A SKU whose product was deleted meanwhile has no row any more and is skipped.
     */
    @Transactional
    public void release(OrderCancelledEvent event) {
        String orderNumber = event.orderNumber();
        StockReservation reservation = reservationRepository.lockByOrderNumber(orderNumber).orElse(null);
        if (reservation == null) {
            reservationRepository.save(StockReservation.builder()
                    .orderNumber(orderNumber)
                    .status(StockReservation.Status.REJECTED)
                    .reason(ORDER_CANCELLED)
                    .createdAt(Instant.now())
                    .build());
            log.warn("Order {} cancelled before its stock was reserved", orderNumber);
            return;
        }
        if (reservation.getStatus() != StockReservation.Status.RESERVED) {
            log.info("Order {} cancelled, reservation {}: nothing to put back", orderNumber, reservation.getStatus());
            return;
        }

        Map<String, Integer> quantities = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (event.items() != null) {
            event.items().stream()
                    .filter(item -> item.skuCode() != null && item.quantity() != null && item.quantity() > 0)
                    .forEach(item -> quantities.merge(item.skuCode(), item.quantity(), Integer::sum));
        }
        Map<String, Inventory> locked = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        if (!quantities.isEmpty()) {
            repository.lockBySkuCodes(quantities.keySet()).forEach(row -> locked.putIfAbsent(row.getSkuCode(), row));
        }
        quantities.forEach((sku, qty) -> {
            Inventory row = locked.get(sku);
            if (row == null) {
                log.warn("Order {} cancelled: no inventory for {} any more, {} unit(s) not put back", orderNumber, sku, qty);
            } else {
                row.setQuantity(row.getQuantity() + qty);
            }
        });
        reservation.setStatus(StockReservation.Status.RELEASED);
        log.info("Order {}: RELEASED {}", orderNumber, quantities);
    }

    /** A released reservation was a successful one: a redelivered order-placed gets the same reply. */
    private void publishResult(StockReservation reservation) {
        String orderNumber = reservation.getOrderNumber();
        if (reservation.getStatus() == StockReservation.Status.REJECTED) {
            outbox.add(KafkaTopics.STOCK_RESERVATION_RESULT, orderNumber, StockRejectedEvent.TYPE,
                    new StockRejectedEvent(orderNumber, reservation.getReason()));
        } else {
            outbox.add(KafkaTopics.STOCK_RESERVATION_RESULT, orderNumber, StockReservedEvent.TYPE,
                    new StockReservedEvent(orderNumber));
        }
    }
}
