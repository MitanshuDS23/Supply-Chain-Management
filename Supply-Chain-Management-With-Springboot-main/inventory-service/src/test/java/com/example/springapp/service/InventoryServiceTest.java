package com.example.springapp.service;

import com.example.common.security.AuthUser;
import com.example.common.security.Roles;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.AdjustStockRequest;
import com.example.springapp.dto.StockChangeRequest;
import com.example.springapp.dto.VoidOperationResponse;
import com.example.springapp.events.InventoryEvent.EventType;
import com.example.springapp.events.InventoryEventPublisher;
import com.example.springapp.models.Inventory;
import com.example.springapp.models.StockOperation;
import com.example.springapp.models.StockTransaction;
import com.example.springapp.models.TransactionType;
import com.example.springapp.repositories.InventoryRepository;
import com.example.springapp.repositories.StockOperationRepository;
import com.example.springapp.repositories.StockTransactionRepository;
import com.example.springapp.service.InventoryService.StockChange;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InventoryServiceTest {

    private static final long PRODUCT = 1L;

    @Mock
    InventoryRepository inventoryRepository;
    @Mock
    StockTransactionRepository transactionRepository;
    @Mock
    StockOperationRepository operationRepository;
    @Mock
    InventoryEventPublisher events;
    @Mock
    ProductClient productClient;

    InventoryService service;
    Inventory inventory;

    /** In-memory stock_operations (unique operation_id) and ledger, for the idempotency tests. */
    final Map<String, StockOperation> operations = new HashMap<>();
    final List<StockTransaction> ledger = new ArrayList<>();

    @BeforeEach
    void setUp() {
        service = new InventoryService(inventoryRepository, transactionRepository, operationRepository, events,
                productClient, mock(PlatformTransactionManager.class));
        inventory = new Inventory();
        inventory.setId(5L);
        inventory.setProductId(PRODUCT);
        inventory.setProductName("Milk");
        inventory.setCurrentStock(15);
        inventory.setReorderLevel(10);
        inventory.setMaxCapacity(100);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    private void stored() {
        when(inventoryRepository.findByProductIdForUpdate(PRODUCT)).thenReturn(Optional.of(inventory));
    }

    private void operationsInMemory() {
        lenient().when(operationRepository.findByOperationId(anyString()))
                .thenAnswer(inv -> Optional.ofNullable(operations.get(inv.<String>getArgument(0))));
        lenient().when(operationRepository.saveAndFlush(any(StockOperation.class))).thenAnswer(inv -> {
            StockOperation operation = inv.getArgument(0);
            if (operations.putIfAbsent(operation.getOperationId(), operation) != null) {
                throw new DataIntegrityViolationException("Duplicate entry for uk_stock_operations_operation_id");
            }
            return operation;
        });
        lenient().when(transactionRepository.save(any(StockTransaction.class))).thenAnswer(inv -> {
            ledger.add(inv.getArgument(0));
            return inv.getArgument(0);
        });
    }

    private static StockChangeRequest qty(int quantity) {
        return new StockChangeRequest(quantity, null, null);
    }

    private static StockChangeRequest op(int quantity, String operationId) {
        return new StockChangeRequest(quantity, null, null, null, operationId);
    }

    private StockTransaction recordedTransaction() {
        ArgumentCaptor<StockTransaction> captor = ArgumentCaptor.forClass(StockTransaction.class);
        verify(transactionRepository).save(captor.capture());
        return captor.getValue();
    }

    /** Net units sold as the sales rate counts them: -sum(SALE) - sum(RETURNED) (SALE rows are negative). */
    private static long netSold(List<StockTransaction> rows) {
        return rows.stream().mapToLong(t -> switch (t.getTransactionType()) {
            case SALE -> -t.getQuantity();
            case RETURNED -> -t.getQuantity();
            default -> 0;
        }).sum();
    }

    private static FeignException feignError(int status) {
        Request request = Request.create(Request.HttpMethod.GET, "http://product-service/products/7", Map.of(), null,
                StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(status).reason("error").request(request).headers(Map.of())
                .body("{\"message\":\"boom\"}", StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("ProductClient#getProductById", response);
    }

    @Test
    void reduceWithInsufficientStockConflictsAndChangesNothing() {
        stored();

        assertThatThrownBy(() -> service.reduceStock(PRODUCT, qty(16))).isInstanceOf(ConflictException.class);

        assertThat(inventory.getCurrentStock()).isEqualTo(15);
        verifyNoInteractions(transactionRepository, events, operationRepository);
    }

    @Test
    void reduceUsesTheRowLockAndRecordsASaleTransaction() {
        stored();

        StockChange change = service.reduceStock(PRODUCT, qty(3));

        assertThat(change.replayed()).isFalse();
        assertThat(inventory.getCurrentStock()).isEqualTo(12);
        verify(inventoryRepository).findByProductIdForUpdate(PRODUCT);
        verify(inventoryRepository, never()).findByProductId(any());
        StockTransaction tx = recordedTransaction();
        assertThat(tx.getTransactionType()).isEqualTo(TransactionType.SALE);
        assertThat(tx.getQuantity()).isEqualTo(-3);
        assertThat(tx.getPreviousStock()).isEqualTo(15);
        assertThat(tx.getNewStock()).isEqualTo(12);
        verify(events).publish(EventType.STOCK_UPDATED, inventory, -3, TransactionType.SALE);
        verify(events, never()).publish(eq(EventType.LOW_STOCK_ALERT), any(), anyInt(), any());
        verifyNoInteractions(operationRepository); // no operationId: today's behaviour
    }

    @Test
    void lowStockAlertIsEmittedExactlyOnceWhenCrossingTheReorderLevel() {
        stored();

        service.reduceStock(PRODUCT, qty(5)); // 15 -> 10: crosses (<= reorder level)
        service.reduceStock(PRODUCT, qty(2)); // 10 -> 8: already low, no new alert
        service.reduceStock(PRODUCT, qty(1)); // 8 -> 7

        verify(events, times(1)).publish(eq(EventType.LOW_STOCK_ALERT), eq(inventory), anyInt(), any());
        verify(events, times(3)).publish(eq(EventType.STOCK_UPDATED), eq(inventory), anyInt(), any());
        verify(events, never()).publish(eq(EventType.OUT_OF_STOCK), any(), anyInt(), any());
    }

    @Test
    void lowStockAlertFiresAgainAfterRecoveringAboveTheReorderLevel() {
        stored();

        service.reduceStock(PRODUCT, qty(6));  // 15 -> 9: alert
        service.restock(PRODUCT, qty(20));     // 9 -> 29: recovered
        service.reduceStock(PRODUCT, qty(25)); // 29 -> 4: alert again

        verify(events, times(2)).publish(eq(EventType.LOW_STOCK_ALERT), eq(inventory), anyInt(), any());
    }

    @Test
    void reachingZeroEmitsOutOfStockAndTheLowStockCrossing() {
        stored();

        service.reduceStock(PRODUCT, qty(15));

        assertThat(inventory.getCurrentStock()).isZero();
        verify(events).publish(EventType.STOCK_UPDATED, inventory, -15, TransactionType.SALE);
        verify(events).publish(EventType.LOW_STOCK_ALERT, inventory, -15, TransactionType.SALE);
        verify(events).publish(EventType.OUT_OF_STOCK, inventory, -15, TransactionType.SALE);
    }

    @Test
    void restockAboveMaxCapacityConflicts() {
        stored();

        assertThatThrownBy(() -> service.restock(PRODUCT, qty(86))).isInstanceOf(ConflictException.class);

        assertThat(inventory.getCurrentStock()).isEqualTo(15);
        verifyNoInteractions(transactionRepository, events);
    }

    @Test
    void restockUpToCapacityIsAllowed() {
        stored();

        service.restock(PRODUCT, qty(85));

        assertThat(inventory.getCurrentStock()).isEqualTo(100);
        assertThat(inventory.getLastRestocked()).isNotNull();
        assertThat(recordedTransaction().getTransactionType()).isEqualTo(TransactionType.RESTOCK);
    }

    @Test
    void releaseReturnsStockWithoutCapacityCheck() {
        inventory.setCurrentStock(95);
        stored();

        service.releaseStock(PRODUCT, qty(10));

        assertThat(inventory.getCurrentStock()).isEqualTo(105);
        StockTransaction tx = recordedTransaction();
        assertThat(tx.getTransactionType()).isEqualTo(TransactionType.RETURNED);
        assertThat(tx.getQuantity()).isEqualTo(10);
        verify(events).publish(EventType.STOCK_UPDATED, inventory, 10, TransactionType.RETURNED);
    }

    @Test
    void adjustSetsTheCountedStockAndRecordsTheReason() {
        stored();

        service.adjustStock(PRODUCT, new AdjustStockRequest(4, "Cycle count"));

        assertThat(inventory.getCurrentStock()).isEqualTo(4);
        StockTransaction tx = recordedTransaction();
        assertThat(tx.getTransactionType()).isEqualTo(TransactionType.ADJUSTMENT);
        assertThat(tx.getQuantity()).isEqualTo(-11);
        assertThat(tx.getNotes()).isEqualTo("Cycle count");
        verify(events).publish(EventType.LOW_STOCK_ALERT, inventory, -11, TransactionType.ADJUSTMENT);
    }

    @Test
    void adjustToTheSameValueIsAuditedButPublishesNothing() {
        stored();

        service.adjustStock(PRODUCT, new AdjustStockRequest(15, "Count confirmed"));

        assertThat(recordedTransaction().getQuantity()).isZero();
        verifyNoInteractions(events);
    }

    @Test
    void raisingTheReorderLevelAboveTheStockRaisesOneAlert() {
        stored();

        service.updateReorderLevel(PRODUCT, 20); // 15 > 10 before, 15 <= 20 after
        service.updateReorderLevel(PRODUCT, 25); // already low

        verify(events, times(1)).publish(EventType.LOW_STOCK_ALERT, inventory, 0, null);
        verifyNoInteractions(transactionRepository);
    }

    @Test
    void mutationOfUnknownProductIs404() {
        when(inventoryRepository.findByProductIdForUpdate(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.reduceStock(99L, qty(1))).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.releaseStock(99L, qty(1))).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createFromProductUsesDefaultsAndRecordsInitialStock() {
        when(productClient.getProductById(7L))
                .thenReturn(new com.example.springapp.dto.ProductSummary(7L, "Bread", 80));
        when(inventoryRepository.saveAndFlush(any(Inventory.class))).thenAnswer(inv -> inv.getArgument(0));

        Inventory created = service.createFromProduct(7L, "Bread", 80, null, null);

        assertThat(created.getReorderLevel()).isEqualTo(10);
        assertThat(created.getMaxCapacity()).isEqualTo(160);
        assertThat(created.getCurrentStock()).isEqualTo(80);
        StockTransaction tx = recordedTransaction();
        assertThat(tx.getTransactionType()).isEqualTo(TransactionType.INITIAL);
        assertThat(tx.getQuantity()).isEqualTo(80);
        verify(events).publish(EventType.STOCK_UPDATED, created, 80, TransactionType.INITIAL);
    }

    @Test
    void createFromProductForExistingRecordConflicts() {
        when(inventoryRepository.existsByProductId(7L)).thenReturn(true);

        assertThatThrownBy(() -> service.createFromProduct(7L, "Bread", 0, 5, 50))
                .isInstanceOf(ConflictException.class);
        verify(inventoryRepository, never()).saveAndFlush(any());
    }

    @Test
    void createFromProductRejectsInitialStockAboveCapacity() {
        assertThatThrownBy(() -> service.createFromProduct(7L, "Bread", 60, 5, 50))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void createFromProductRefusesUnknownProductsAndReportsAProductServiceOutage() {
        when(productClient.getProductById(7L)).thenThrow(feignError(404));
        when(productClient.getProductById(8L)).thenThrow(feignError(503));

        assertThatThrownBy(() -> service.createFromProduct(7L, "Ghost", 5, null, null))
                .isInstanceOf(ResourceNotFoundException.class).hasMessageContaining("Product not found with id: 7");
        assertThatThrownBy(() -> service.createFromProduct(8L, "Bread", 5, null, null))
                .isInstanceOf(com.example.common.web.ServiceUnavailableException.class);
        verify(inventoryRepository, never()).saveAndFlush(any());
        verifyNoInteractions(transactionRepository, events);
    }

    @Test
    void reduceAsAdjustmentIsNotRecordedAsASale() {
        stored();

        service.reduceStock(PRODUCT, new StockChangeRequest(4, null, "Reversing a receipt", "adjustment"));

        assertThat(inventory.getCurrentStock()).isEqualTo(11);
        assertThat(recordedTransaction().getTransactionType()).isEqualTo(TransactionType.ADJUSTMENT);
        verify(events).publish(EventType.STOCK_UPDATED, inventory, -4, TransactionType.ADJUSTMENT);
    }

    @Test
    void aServiceNamingItselfAsPerformerIsRecordedOnce() {
        stored();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthUser("order-service", null, List.of(Roles.SERVICE)), "token", List.of()));

        service.reduceStock(PRODUCT, new StockChangeRequest(1, "order-service", "Order #7 placed"));
        service.reduceStock(PRODUCT, new StockChangeRequest(1, "po:PO-1", "Receipt reversal"));

        ArgumentCaptor<StockTransaction> captor = ArgumentCaptor.forClass(StockTransaction.class);
        verify(transactionRepository, times(2)).save(captor.capture());
        assertThat(captor.getAllValues()).extracting(StockTransaction::getPerformedBy)
                .containsExactly("order-service", "po:PO-1 (via order-service)");
    }

    // ---------------------------------------------------------------- idempotent operations (operationId)

    @Test
    void anOperationIsAppliedOnceAndItsReplayChangesNothing() {
        stored();
        operationsInMemory();

        StockChange first = service.reduceStock(PRODUCT, op(3, "rsv-a1-0"));
        StockChange replay = service.reduceStock(PRODUCT, op(3, "rsv-a1-0"));

        assertThat(first.replayed()).isFalse();
        assertThat(replay.replayed()).isTrue();
        assertThat(replay.inventory().getCurrentStock()).isEqualTo(12);
        assertThat(ledger).hasSize(1);
        verify(events, times(1)).publish(eq(EventType.STOCK_UPDATED), any(), anyInt(), any());
        StockOperation operation = operations.get("rsv-a1-0");
        assertThat(operation.getStatus()).isEqualTo(StockOperation.Status.APPLIED);
        assertThat(operation.getKind()).isEqualTo(StockOperation.Kind.REDUCE);
        assertThat(operation.getQuantity()).isEqualTo(3);
        assertThat(operation.getLedgerType()).isEqualTo(TransactionType.SALE);
        assertThat(operation.getProductId()).isEqualTo(PRODUCT);
        assertThat(operation.getCreatedAt()).isNotNull();
    }

    @Test
    void aReplayIsAnsweredEvenWhenTheChangeWouldNoLongerBeAllowed() {
        stored();
        operationsInMemory();

        service.reduceStock(PRODUCT, op(15, "rsv-a2-0")); // 15 -> 0

        assertThat(service.reduceStock(PRODUCT, op(15, "rsv-a2-0")).replayed()).isTrue();
        assertThat(inventory.getCurrentStock()).isZero();
        assertThat(ledger).hasSize(1);
    }

    @Test
    void voidingAnAppliedOperationReversesItWithALedgerEntry() {
        stored();
        operationsInMemory();
        service.reduceStock(PRODUCT, op(3, "rsv-a3-0"));

        VoidOperationResponse result = service.voidOperation("rsv-a3-0", PRODUCT);

        assertThat(result.operationId()).isEqualTo("rsv-a3-0");
        assertThat(result.status()).isEqualTo(StockOperation.Status.VOIDED);
        assertThat(result.applied()).isTrue();
        assertThat(result.inventory()).isSameAs(inventory);
        assertThat(inventory.getCurrentStock()).isEqualTo(15);
        StockTransaction reversal = ledger.get(1);
        assertThat(reversal.getTransactionType()).isEqualTo(TransactionType.RETURNED);
        assertThat(reversal.getQuantity()).isEqualTo(3);
        assertThat(reversal.getPreviousStock()).isEqualTo(12);
        assertThat(reversal.getNewStock()).isEqualTo(15);
        assertThat(reversal.getNotes()).isEqualTo("Voided operation rsv-a3-0");
        assertThat(operations.get("rsv-a3-0").getStatus()).isEqualTo(StockOperation.Status.VOIDED);
        assertThat(operations.get("rsv-a3-0").getVoidedAt()).isNotNull();
        verify(events).publish(EventType.STOCK_UPDATED, inventory, 3, TransactionType.RETURNED);
    }

    /** The original entry and its reversal cancel out in stock and in the sales rate (SALE - RETURNED). */
    @ParameterizedTest(name = "{0} recorded as {1} is reversed as {2}")
    @CsvSource({
            "REDUCE, SALE, RETURNED",
            "REDUCE, ADJUSTMENT, ADJUSTMENT",
            "REDUCE, DAMAGED, ADJUSTMENT",
            "RELEASE, RETURNED, SALE",
            "RESTOCK, RESTOCK, ADJUSTMENT" })
    void voidingNetsOutInStockAndSalesRate(StockOperation.Kind kind, TransactionType recorded,
            TransactionType reversal) {
        stored();
        operationsInMemory();
        String id = "op-" + kind + "-" + recorded;
        Function<StockChangeRequest, StockChange> call = switch (kind) {
            case REDUCE -> request -> service.reduceStock(PRODUCT, request);
            case RELEASE -> request -> service.releaseStock(PRODUCT, request);
            case RESTOCK -> request -> service.restock(PRODUCT, request);
        };
        call.apply(new StockChangeRequest(4, null, null, kind == StockOperation.Kind.REDUCE ? recorded.name() : null,
                id));

        assertThat(service.voidOperation(id, PRODUCT).applied()).isTrue();

        assertThat(inventory.getCurrentStock()).isEqualTo(15);
        assertThat(ledger).extracting(StockTransaction::getTransactionType).containsExactly(recorded, reversal);
        assertThat(ledger.stream().mapToInt(StockTransaction::getQuantity).sum()).isZero();
        assertThat(netSold(ledger)).isZero();
        assertThat(InventoryService.inverseLedgerType(operations.get(id))).isEqualTo(reversal);
    }

    @Test
    void aVoidBeforeTheOriginalLeavesATombstoneAndTheLateOriginalIsRefused() {
        stored();
        operationsInMemory();

        VoidOperationResponse result = service.voidOperation("rsv-a4-0", PRODUCT);

        assertThat(result.applied()).isFalse();
        assertThat(result.status()).isEqualTo(StockOperation.Status.VOIDED);
        assertThat(result.inventory()).isNull();
        StockOperation tombstone = operations.get("rsv-a4-0");
        assertThat(tombstone.getStatus()).isEqualTo(StockOperation.Status.VOIDED);
        assertThat(tombstone.getQuantity()).isZero();
        assertThat(tombstone.getKind()).isNull();
        assertThat(tombstone.getProductId()).isEqualTo(PRODUCT);

        assertThatThrownBy(() -> service.reduceStock(PRODUCT, op(3, "rsv-a4-0")))
                .isInstanceOf(ConflictException.class).hasMessage("Stock operation rsv-a4-0 was voided");
        assertThat(inventory.getCurrentStock()).isEqualTo(15);
        assertThat(ledger).isEmpty();
        verifyNoInteractions(events);
    }

    @Test
    void voidingTwiceIsANoOp() {
        stored();
        operationsInMemory();
        service.releaseStock(PRODUCT, op(5, "cnl-a5-0")); // 15 -> 20

        assertThat(service.voidOperation("cnl-a5-0", PRODUCT).applied()).isTrue();
        VoidOperationResponse again = service.voidOperation("cnl-a5-0", PRODUCT);

        assertThat(again.applied()).isFalse();
        assertThat(again.status()).isEqualTo(StockOperation.Status.VOIDED);
        assertThat(inventory.getCurrentStock()).isEqualTo(15);
        assertThat(ledger).hasSize(2);
    }

    @Test
    void aReleaseOrRestockWhoseStockWasConsumedCannotBeVoided() {
        stored();
        operationsInMemory();
        service.restock(PRODUCT, op(10, "rcv-a6-0"));  // 15 -> 25
        service.releaseStock(PRODUCT, op(5, "cnl-a6-0")); // 25 -> 30
        service.reduceStock(PRODUCT, qty(26));          // 30 -> 4: units sold since

        assertThatThrownBy(() -> service.voidOperation("rcv-a6-0", PRODUCT))
                .isInstanceOf(ConflictException.class).hasMessage("Cannot void rcv-a6-0: stock already consumed");
        assertThatThrownBy(() -> service.voidOperation("cnl-a6-0", PRODUCT))
                .isInstanceOf(ConflictException.class).hasMessage("Cannot void cnl-a6-0: stock already consumed");

        assertThat(inventory.getCurrentStock()).isEqualTo(4);
        assertThat(operations.get("rcv-a6-0").getStatus()).isEqualTo(StockOperation.Status.APPLIED);
        assertThat(operations.get("cnl-a6-0").getStatus()).isEqualTo(StockOperation.Status.APPLIED);
        assertThat(ledger).hasSize(3);
    }

    @Test
    void reversingAReduceSkipsTheCapacityCheck() {
        stored();
        operationsInMemory();
        service.reduceStock(PRODUCT, op(10, "rsv-a7-0")); // 15 -> 5
        service.restock(PRODUCT, qty(95));                // 5 -> 100 (full)

        assertThat(service.voidOperation("rsv-a7-0", PRODUCT).applied()).isTrue();
        assertThat(inventory.getCurrentStock()).isEqualTo(110);
    }

    @Test
    void aVoidForAProductWithoutInventoryLeavesATombstone() {
        when(inventoryRepository.findByProductIdForUpdate(99L)).thenReturn(Optional.empty());
        operationsInMemory();

        VoidOperationResponse result = service.voidOperation("rsv-a8-0", 99L);

        assertThat(result.applied()).isFalse();
        assertThat(operations.get("rsv-a8-0").getProductId()).isEqualTo(99L);
        assertThat(operations.get("rsv-a8-0").isVoided()).isTrue();
    }

    @Test
    void anAppliedOperationWhoseInventoryWasDeletedCannotBeVoided() {
        operationsInMemory();
        operations.put("rsv-a9-0", StockOperation.applied("rsv-a9-0", PRODUCT, StockOperation.Kind.REDUCE, 2,
                TransactionType.SALE));
        when(inventoryRepository.findByProductIdForUpdate(PRODUCT)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.voidOperation("rsv-a9-0", PRODUCT)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("no longer has an inventory record");
        assertThat(operations.get("rsv-a9-0").getStatus()).isEqualTo(StockOperation.Status.APPLIED);
    }

    @Test
    void anOperationIdCannotBeReusedForAnotherProductOrAnotherChange() {
        stored();
        operationsInMemory();
        Inventory other = new Inventory();
        other.setProductId(2L);
        other.setCurrentStock(50);
        other.setReorderLevel(5);
        other.setMaxCapacity(100);
        when(inventoryRepository.findByProductIdForUpdate(2L)).thenReturn(Optional.of(other));
        service.reduceStock(PRODUCT, op(3, "rsv-b1-0"));

        assertThatThrownBy(() -> service.reduceStock(2L, op(3, "rsv-b1-0"))).isInstanceOf(ConflictException.class)
                .hasMessageContaining("belongs to product 1");
        assertThatThrownBy(() -> service.voidOperation("rsv-b1-0", 2L)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("belongs to product 1");
        assertThatThrownBy(() -> service.releaseStock(PRODUCT, op(3, "rsv-b1-0")))
                .isInstanceOf(ConflictException.class).hasMessageContaining("different change");
        assertThatThrownBy(() -> service.reduceStock(PRODUCT, op(4, "rsv-b1-0")))
                .isInstanceOf(ConflictException.class).hasMessageContaining("different change");

        assertThat(inventory.getCurrentStock()).isEqualTo(12);
        assertThat(other.getCurrentStock()).isEqualTo(50);
        assertThat(operations.get("rsv-b1-0").getStatus()).isEqualTo(StockOperation.Status.APPLIED);
    }

    @Test
    void aConcurrentlyInsertedTombstoneIsReadBackAsAlreadyVoided() {
        when(inventoryRepository.findByProductIdForUpdate(99L)).thenReturn(Optional.empty());
        StockOperation winner = StockOperation.tombstone("rsv-b2-0", 99L);
        when(operationRepository.findByOperationId("rsv-b2-0")).thenReturn(Optional.empty(), Optional.of(winner));
        when(operationRepository.saveAndFlush(any(StockOperation.class)))
                .thenThrow(new DataIntegrityViolationException("Duplicate entry"));

        VoidOperationResponse result = service.voidOperation("rsv-b2-0", 99L);

        assertThat(result.applied()).isFalse();
        assertThat(result.status()).isEqualTo(StockOperation.Status.VOIDED);
        verify(operationRepository, times(1)).saveAndFlush(any());
    }

    // ---------------------------------------------------------------- product-events and paging

    @Test
    void productCreatedEventCarriesTheInitialStockSettings() {
        when(inventoryRepository.existsByProductId(7L)).thenReturn(false);
        when(inventoryRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.createDefaultIfMissing(7L, "Bread", 40, 12, 150)).isTrue();

        ArgumentCaptor<Inventory> captor = ArgumentCaptor.forClass(Inventory.class);
        verify(inventoryRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getCurrentStock()).isEqualTo(40);
        assertThat(captor.getValue().getReorderLevel()).isEqualTo(12);
        assertThat(captor.getValue().getMaxCapacity()).isEqualTo(150);
    }

    @Test
    void productCreatedEventWithoutSettingsFallsBackToDefaults() {
        when(inventoryRepository.existsByProductId(7L)).thenReturn(false);
        when(inventoryRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.createDefaultIfMissing(7L, "Bread", null, null, null)).isTrue();

        ArgumentCaptor<Inventory> captor = ArgumentCaptor.forClass(Inventory.class);
        verify(inventoryRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getCurrentStock()).isZero();
        assertThat(captor.getValue().getReorderLevel()).isEqualTo(InventoryService.DEFAULT_REORDER_LEVEL);
        assertThat(captor.getValue().getMaxCapacity()).isEqualTo(InventoryService.DEFAULT_MAX_CAPACITY);
    }

    @ParameterizedTest(name = "reorderLevel {0}, maxCapacity {1} -> {2}, {3}")
    @CsvSource({
            "12, 150, 12, 150", // valid: used as sent
            "0, 80, 0, 80", // the bounds create-from-product accepts: level 0, capacity = initial stock
            "-1, 150, 10, 150", // negative reorder level: default
            "12, 0, 12, 160", // capacity not positive: default (twice the initial stock)
            "12, -5, 12, 160",
            "12, 79, 12, 160", // capacity below the initial stock: default
            ", , 10, 160"}) // missing: defaults
    void productCreatedEventStockSettingsAreUsedOnlyWhenCreateFromProductWouldAcceptThem(Integer reorderLevel,
            Integer maxCapacity, int expectedLevel, int expectedCapacity) {
        when(inventoryRepository.existsByProductId(7L)).thenReturn(false);
        when(inventoryRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(service.createDefaultIfMissing(7L, "Bread", 80, reorderLevel, maxCapacity)).isTrue();

        ArgumentCaptor<Inventory> captor = ArgumentCaptor.forClass(Inventory.class);
        verify(inventoryRepository).saveAndFlush(captor.capture());
        assertThat(captor.getValue().getCurrentStock()).isEqualTo(80);
        assertThat(captor.getValue().getReorderLevel()).isEqualTo(expectedLevel);
        assertThat(captor.getValue().getMaxCapacity()).isEqualTo(expectedCapacity);
    }

    @Test
    void defaultCapacityDoesNotOverflowForHugeInitialStock() {
        assertThat(InventoryService.defaultCapacity(0)).isEqualTo(InventoryService.DEFAULT_MAX_CAPACITY);
        assertThat(InventoryService.defaultCapacity(80)).isEqualTo(160);
        assertThat(InventoryService.defaultCapacity(Integer.MAX_VALUE - 1)).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void productCreatedEventIsIdempotent() {
        when(inventoryRepository.existsByProductId(7L)).thenReturn(true);

        assertThat(service.createDefaultIfMissing(7L, "Bread")).isFalse();
        verify(inventoryRepository, never()).saveAndFlush(any());
    }

    @Test
    void productDeletedEventWritesOffTheStockRemovesTheRecordAndIsIdempotent() {
        stored();
        when(inventoryRepository.findByProductIdForUpdate(8L)).thenReturn(Optional.empty());

        assertThat(service.deleteForProduct(PRODUCT)).isTrue();
        assertThat(service.deleteForProduct(8L)).isFalse();

        verify(inventoryRepository).delete(inventory);
        StockTransaction writeOff = recordedTransaction();
        assertThat(writeOff.getProductId()).isEqualTo(PRODUCT);
        assertThat(writeOff.getTransactionType()).isEqualTo(TransactionType.ADJUSTMENT);
        assertThat(writeOff.getQuantity()).isEqualTo(-15);
        assertThat(writeOff.getPreviousStock()).isEqualTo(15);
        assertThat(writeOff.getNewStock()).isZero();
        assertThat(writeOff.getNotes()).isEqualTo("Product deleted - stock written off");
        assertThat(writeOff.getPerformedBy()).isEqualTo("product-events");
        verifyNoInteractions(events);
    }

    @Test
    void deletingAnEmptyStockRecordWritesNothingOff() {
        inventory.setCurrentStock(0);
        stored();

        assertThat(service.deleteForProduct(PRODUCT)).isTrue();

        verify(inventoryRepository).delete(inventory);
        verifyNoInteractions(transactionRepository, events);
    }

    @Test
    void productUpdatedEventSyncsTheName() {
        stored();

        service.syncProductName(PRODUCT, "Whole Milk");

        assertThat(inventory.getProductName()).isEqualTo("Whole Milk");
    }

    @Test
    void invalidPagingIs400() {
        assertThatThrownBy(() -> service.getAllInventory(-1, 10)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getAllInventory(0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getAllInventory(0, 501)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getAllInventory(Integer.MAX_VALUE, 2)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(inventoryRepository);
    }

    @Test
    void lowStockFlagIncludesTheReorderLevelItself() {
        inventory.setCurrentStock(10);
        assertThat(inventory.isLowStock()).isTrue();
        inventory.setCurrentStock(11);
        assertThat(inventory.isLowStock()).isFalse();
    }
}
