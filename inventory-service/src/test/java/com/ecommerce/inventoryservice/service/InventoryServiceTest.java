package com.ecommerce.inventoryservice.service;

import com.ecommerce.inventoryservice.dto.InventoryResponse;
import com.ecommerce.inventoryservice.event.OrderCancelledEvent;
import com.ecommerce.inventoryservice.event.OrderPlacedEvent;
import com.ecommerce.inventoryservice.event.StockRejectedEvent;
import com.ecommerce.inventoryservice.event.StockReservedEvent;
import com.ecommerce.inventoryservice.exception.NotFoundException;
import com.ecommerce.inventoryservice.model.Inventory;
import com.ecommerce.inventoryservice.model.StockReservation;
import com.ecommerce.inventoryservice.outbox.Outbox;
import com.ecommerce.inventoryservice.repository.InventoryRepository;
import com.ecommerce.inventoryservice.repository.StockReservationRepository;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    @Mock
    private InventoryRepository repository;
    @Mock
    private StockReservationRepository reservationRepository;
    @Mock
    private Outbox outbox;
    @InjectMocks
    private InventoryService service;

    private static Inventory row(String sku, int quantity) {
        return Inventory.builder().id(1L).skuCode(sku).quantity(quantity).build();
    }

    private static OrderPlacedEvent order(String number, OrderPlacedEvent.Item... items) {
        return new OrderPlacedEvent(number, items == null ? null : Arrays.asList(items));
    }

    private static OrderPlacedEvent.Item line(String sku, Integer qty) {
        return new OrderPlacedEvent.Item(sku, qty);
    }

    private StockReservation savedReservation() {
        ArgumentCaptor<StockReservation> captor = ArgumentCaptor.forClass(StockReservation.class);
        verify(reservationRepository).save(captor.capture());
        return captor.getValue();
    }

    @Nested
    class Reads {

        @Test
        void singleSku() {
            when(repository.findBySkuCode("SKU-1")).thenReturn(Optional.of(row("SKU-1", 3)));
            assertThat(service.getStock("SKU-1")).isEqualTo(new InventoryResponse("SKU-1", true, 3));
        }

        @Test
        void zeroStockIsNotInStock() {
            when(repository.findBySkuCode("SKU-1")).thenReturn(Optional.of(row("SKU-1", 0)));
            assertThat(service.getStock("SKU-1").inStock()).isFalse();
        }

        @Test
        void unknownSingleSkuIsNotFound() {
            when(repository.findBySkuCode("NOPE")).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.getStock("NOPE")).isInstanceOf(NotFoundException.class);
        }

        @Test
        void batchReportsEveryRequestedSkuOnceAndUnknownAsZero() {
            when(repository.findBySkuCodeIn(List.of("A", "B", "A"))).thenReturn(List.of(row("A", 4)));

            assertThat(service.getStock(List.of("A", "B", "A"))).containsExactly(
                    new InventoryResponse("A", true, 4),
                    new InventoryResponse("B", false, 0));
        }

        @Test
        void batchMatchesSkusInAnyCaseAndAnswersWithTheStoredSpelling() {
            // MySQL's collation finds "SKU-1" for "sku-1"; the answer must not report it as 0.
            when(repository.findBySkuCodeIn(List.of("sku-1", "SKU-1"))).thenReturn(List.of(row("SKU-1", 4)));

            assertThat(service.getStock(List.of("sku-1", "SKU-1")))
                    .containsExactly(new InventoryResponse("SKU-1", true, 4));
        }
    }

    @Nested
    class AdminAndProductEvents {

        @Test
        void setQuantityLocksTheRowAndSetsAnAbsoluteValue() {
            Inventory inventory = row("SKU-1", 3);
            when(repository.lockBySkuCode("SKU-1")).thenReturn(Optional.of(inventory));

            assertThat(service.setQuantity("SKU-1", 50)).isEqualTo(new InventoryResponse("SKU-1", true, 50));
            assertThat(inventory.getQuantity()).isEqualTo(50);
        }

        @Test
        void setQuantityOfUnknownSkuIsNotFound() {
            when(repository.lockBySkuCode("NOPE")).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.setQuantity("NOPE", 1)).isInstanceOf(NotFoundException.class);
        }

        @Test
        void createIfAbsentCreatesTheRow() {
            when(repository.existsBySkuCode("SKU-1")).thenReturn(false);

            service.createIfAbsent("SKU-1", 12);

            ArgumentCaptor<Inventory> saved = ArgumentCaptor.forClass(Inventory.class);
            verify(repository).save(saved.capture());
            assertThat(saved.getValue().getSkuCode()).isEqualTo("SKU-1");
            assertThat(saved.getValue().getQuantity()).isEqualTo(12);
        }

        @Test
        void redeliveredCreateDoesNotResetStock() {
            when(repository.existsBySkuCode("SKU-1")).thenReturn(true);

            service.createIfAbsent("SKU-1", 12);

            verify(repository, never()).save(any());
        }

        @Test
        void negativeInitialStockIsStoredAsZero() {
            when(repository.existsBySkuCode("SKU-1")).thenReturn(false);

            service.createIfAbsent("SKU-1", -4);

            ArgumentCaptor<Inventory> saved = ArgumentCaptor.forClass(Inventory.class);
            verify(repository).save(saved.capture());
            assertThat(saved.getValue().getQuantity()).isZero();
        }

        @Test
        void deleteIsIdempotent() {
            when(repository.deleteBySkuCode("NOPE")).thenReturn(0);
            service.delete("NOPE");
            verify(repository).deleteBySkuCode("NOPE");
        }
    }

    @Nested
    class Reserve {

        private void noStoredOutcome(String orderNumber) {
            when(reservationRepository.findByOrderNumber(orderNumber)).thenReturn(Optional.empty());
            when(reservationRepository.save(any(StockReservation.class))).thenAnswer(inv -> inv.getArgument(0));
        }

        @Test
        void deductsEveryLineWhenAllCanBeServed() {
            noStoredOutcome("o-1");
            Inventory a = row("A", 5);
            Inventory b = row("B", 2);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(a, b));

            service.reserve(order("o-1", line("A", 3), line("B", 2)));

            assertThat(a.getQuantity()).isEqualTo(2);
            assertThat(b.getQuantity()).isZero();
            StockReservation r = savedReservation();
            assertThat(r.getStatus()).isEqualTo(StockReservation.Status.RESERVED);
            assertThat(r.getReason()).isNull();
            assertThat(r.getOrderNumber()).isEqualTo("o-1");
            verify(outbox).add("stock-reservation-result", "o-1", "stockReserved", new StockReservedEvent("o-1"));
        }

        @Test
        void duplicateLinesForOneSkuAreSummedBeforeChecking() {
            noStoredOutcome("o-1");
            Inventory a = row("A", 5);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(a));

            // 3 + 3 > 5: must be rejected even though each line alone would fit.
            service.reserve(order("o-1", line("A", 3), line("A", 3)));

            assertThat(a.getQuantity()).isEqualTo(5);
            assertThat(savedReservation().getStatus()).isEqualTo(StockReservation.Status.REJECTED);
            verify(outbox).add("stock-reservation-result", "o-1", "stockRejected", new StockRejectedEvent("o-1", "Insufficient stock for A"));
        }

        @Test
        void linesInDifferentCaseCountAsOneSkuAndCannotOversell() {
            noStoredOutcome("o-1");
            Inventory row = row("SKU-1", 1);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(row));

            // Each line alone fits the single unit; together they must not.
            service.reserve(order("o-1", line("SKU-1", 1), line("sku-1", 1)));

            assertThat(row.getQuantity()).isEqualTo(1);
            assertThat(savedReservation().getStatus()).isEqualTo(StockReservation.Status.REJECTED);
        }

        @Test
        void lineInAnotherCaseReservesTheStoredRow() {
            noStoredOutcome("o-1");
            Inventory row = row("SKU-1", 5);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(row));

            service.reserve(order("o-1", line("sku-1", 2)));

            assertThat(row.getQuantity()).isEqualTo(3);
            verify(outbox).add("stock-reservation-result", "o-1", "stockReserved", new StockReservedEvent("o-1"));
        }

        @Test
        @SuppressWarnings("unchecked")
        void locksRowsInSkuOrderToAvoidDeadlocks() {
            noStoredOutcome("o-1");
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(row("A", 9), row("M", 9), row("Z", 9)));

            service.reserve(order("o-1", line("Z", 1), line("A", 1), line("M", 1)));

            ArgumentCaptor<Collection<String>> skus = ArgumentCaptor.forClass(Collection.class);
            verify(repository).lockBySkuCodes(skus.capture());
            assertThat(new ArrayList<>(skus.getValue())).containsExactly("A", "M", "Z");
        }

        @Test
        void insufficientStockOnOneLineDeductsNothing() {
            noStoredOutcome("o-1");
            Inventory a = row("A", 5);
            Inventory b = row("B", 1);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(a, b));

            service.reserve(order("o-1", line("A", 1), line("B", 2)));

            assertThat(a.getQuantity()).isEqualTo(5);
            assertThat(b.getQuantity()).isEqualTo(1);
            StockReservation r = savedReservation();
            assertThat(r.getStatus()).isEqualTo(StockReservation.Status.REJECTED);
            assertThat(r.getReason()).isEqualTo("Insufficient stock for B");
        }

        @Test
        void unknownSkuIsRejected() {
            noStoredOutcome("o-1");
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(row("A", 5)));

            service.reserve(order("o-1", line("A", 1), line("GHOST", 1)));

            assertThat(savedReservation().getReason()).isEqualTo("Unknown SKU GHOST");
            verify(outbox).add("stock-reservation-result", "o-1", "stockRejected", new StockRejectedEvent("o-1", "Unknown SKU GHOST"));
        }

        @Test
        void emptyOrMissingItemsAreRejectedWithoutLocking() {
            noStoredOutcome("o-1");
            service.reserve(new OrderPlacedEvent("o-1", List.of()));
            assertThat(savedReservation().getReason()).isEqualTo("Order has no items");
            verify(repository, never()).lockBySkuCodes(anyCollection());
        }

        @Test
        void nullItemListIsRejected() {
            noStoredOutcome("o-1");
            service.reserve(new OrderPlacedEvent("o-1", null));
            assertThat(savedReservation().getReason()).isEqualTo("Order has no items");
        }

        static List<OrderPlacedEvent.Item> invalidLines() {
            return List.of(line(null, 1), line("A", null), line("A", 0), line("A", -2));
        }

        @ParameterizedTest
        @MethodSource("invalidLines")
        void invalidLinesAreRejectedWithoutLocking(OrderPlacedEvent.Item bad) {
            noStoredOutcome("o-1");

            service.reserve(order("o-1", line("B", 1), bad));

            assertThat(savedReservation().getReason()).isEqualTo("Invalid order line");
            verify(repository, never()).lockBySkuCodes(anyCollection());
        }

        @Test
        void redeliveredOrderIsNotAppliedTwiceButTheResultIsResent() {
            when(reservationRepository.findByOrderNumber("o-1")).thenReturn(Optional.of(StockReservation.builder()
                    .orderNumber("o-1").status(StockReservation.Status.RESERVED).createdAt(Instant.now()).build()));

            service.reserve(order("o-1", line("A", 1)));

            verify(repository, never()).lockBySkuCodes(anyCollection());
            verify(reservationRepository, never()).save(any());
            verify(outbox).add("stock-reservation-result", "o-1", "stockReserved", new StockReservedEvent("o-1"));
        }

        @Test
        void redeliveredRejectedOrderResendsTheRejection() {
            when(reservationRepository.findByOrderNumber("o-1")).thenReturn(Optional.of(StockReservation.builder()
                    .orderNumber("o-1").status(StockReservation.Status.REJECTED).reason("Insufficient stock for A")
                    .createdAt(Instant.now()).build()));

            service.reserve(order("o-1", line("A", 1)));

            verify(outbox).add("stock-reservation-result", "o-1", "stockRejected", new StockRejectedEvent("o-1", "Insufficient stock for A"));
        }
    }

    @Nested
    class Release {

        private StockReservation reservation(StockReservation.Status status) {
            StockReservation reservation = StockReservation.builder()
                    .orderNumber("o-1").status(status).createdAt(Instant.now()).build();
            when(reservationRepository.lockByOrderNumber("o-1")).thenReturn(Optional.of(reservation));
            return reservation;
        }

        private OrderCancelledEvent cancelled(OrderPlacedEvent.Item... items) {
            return new OrderCancelledEvent("o-1", Arrays.asList(items));
        }

        @Test
        void reservedStockIsPutBackOnceAndTheReservationReleased() {
            StockReservation reservation = reservation(StockReservation.Status.RESERVED);
            Inventory a = row("A", 3);
            Inventory b = row("B", 0);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(a, b));

            service.release(cancelled(line("A", 2), line("B", 1)));

            assertThat(a.getQuantity()).isEqualTo(5);
            assertThat(b.getQuantity()).isEqualTo(1);
            assertThat(reservation.getStatus()).isEqualTo(StockReservation.Status.RELEASED);
            verify(outbox, never()).add(any(), any(), any(), any());
        }

        @Test
        void linesForOneSkuInAnyCaseAreSummed() {
            reservation(StockReservation.Status.RESERVED);
            Inventory a = row("SKU-1", 0);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(a));

            service.release(cancelled(line("SKU-1", 2), line("sku-1", 1)));

            assertThat(a.getQuantity()).isEqualTo(3);
        }

        @Test
        void aSkuWithoutARowAnyMoreIsSkipped() {
            StockReservation reservation = reservation(StockReservation.Status.RESERVED);
            Inventory a = row("A", 1);
            when(repository.lockBySkuCodes(anyCollection())).thenReturn(List.of(a));

            service.release(cancelled(line("A", 1), line("DELETED", 4)));

            assertThat(a.getQuantity()).isEqualTo(2);
            assertThat(reservation.getStatus()).isEqualTo(StockReservation.Status.RELEASED);
        }

        @ParameterizedTest
        @EnumSource(value = StockReservation.Status.class, names = {"REJECTED", "RELEASED"})
        void nothingIsPutBackWhenNothingIsHeld(StockReservation.Status status) {
            StockReservation reservation = reservation(status);

            service.release(cancelled(line("A", 1)));

            verify(repository, never()).lockBySkuCodes(anyCollection());
            assertThat(reservation.getStatus()).isEqualTo(status);
        }

        @Test
        void cancellationBeforeTheReservationBlocksALateOrderPlaced() {
            when(reservationRepository.lockByOrderNumber("o-1")).thenReturn(Optional.empty());

            service.release(cancelled(line("A", 1)));

            StockReservation saved = savedReservation();
            assertThat(saved.getStatus()).isEqualTo(StockReservation.Status.REJECTED);
            assertThat(saved.getReason()).isEqualTo("Order cancelled");
            verify(repository, never()).lockBySkuCodes(anyCollection());
        }

        @Test
        void aRedeliveredOrderPlacedAfterTheReleaseGetsTheReservedReplyAgain() {
            when(reservationRepository.findByOrderNumber("o-1")).thenReturn(Optional.of(StockReservation.builder()
                    .orderNumber("o-1").status(StockReservation.Status.RELEASED).createdAt(Instant.now()).build()));

            service.reserve(order("o-1", line("A", 1)));

            verify(repository, never()).lockBySkuCodes(anyCollection());
            verify(outbox).add("stock-reservation-result", "o-1", "stockReserved", new StockReservedEvent("o-1"));
        }
    }
}
