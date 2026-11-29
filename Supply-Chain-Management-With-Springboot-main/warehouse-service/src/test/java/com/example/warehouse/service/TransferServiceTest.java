package com.example.warehouse.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.warehouse.domain.StockTransfer;
import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.domain.WarehouseStock;
import com.example.warehouse.dto.CreateTransferRequest;
import com.example.warehouse.dto.TransferResponse;
import com.example.warehouse.events.WarehouseEventPublisher;
import com.example.warehouse.events.WarehouseEventType;
import com.example.warehouse.repository.StockTransferRepository;
import com.example.warehouse.repository.WarehouseRepository;
import com.example.warehouse.repository.WarehouseStockRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Optional;

import static com.example.warehouse.TestSupport.authenticate;
import static com.example.warehouse.TestSupport.stock;
import static com.example.warehouse.TestSupport.transfer;
import static com.example.warehouse.TestSupport.warehouse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Transfer state machine with the real {@link StockLedger} on top of mocked repositories. */
@ExtendWith(MockitoExtension.class)
class TransferServiceTest {

    @Mock
    private StockTransferRepository transfers;
    @Mock
    private WarehouseRepository warehouses;
    @Mock
    private WarehouseStockRepository stockRepo;
    @Mock
    private CatalogService catalog;
    @Mock
    private WarehouseEventPublisher events;

    private TransferService service;

    @BeforeEach
    void setUp() {
        StockLedger ledger = new StockLedger(warehouses, stockRepo, events, 90);
        service = new TransferService(transfers, ledger, catalog, events);
        lenient().when(warehouses.findById(1L)).thenReturn(Optional.of(warehouse(1, "WH-NORTH", 1000, true)));
        lenient().when(warehouses.findById(2L)).thenReturn(Optional.of(warehouse(2, "WH-SOUTH", 100, true)));
        lenient().when(warehouses.findById(3L)).thenReturn(Optional.of(warehouse(3, "WH-OLD", 100, false)));
        lenient().when(warehouses.findByIdForUpdate(1L)).thenReturn(Optional.of(warehouse(1, "WH-NORTH", 1000, true)));
        lenient().when(warehouses.findByIdForUpdate(2L)).thenReturn(Optional.of(warehouse(2, "WH-SOUTH", 100, true)));
        lenient().when(transfers.save(any(StockTransfer.class))).thenAnswer(inv -> {
            StockTransfer t = inv.getArgument(0);
            if (t.getId() == null) {
                t.setId(2L);
                t.setCreatedAt(Instant.parse("2026-11-16T09:00:00Z"));
            }
            return t;
        });
        lenient().when(stockRepo.save(any(WarehouseStock.class))).thenAnswer(inv -> inv.getArgument(0));
        authenticate("warehouse", "WAREHOUSE_STAFF");
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private StockTransfer given(StockTransfer t) {
        lenient().when(transfers.findByIdForUpdate(t.getId())).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    void createRequestsTransferAndNumbersIt() {
        when(stockRepo.findProductName(1L, 7L)).thenReturn(Optional.of("Milk"));

        TransferResponse t = service.create(new CreateTransferRequest(1L, 2L, 7L, 20, "rebalance"));

        assertThat(t.transferNumber()).isEqualTo("TR-20261116-0002");
        assertThat(t.status()).isEqualTo(TransferStatus.REQUESTED);
        assertThat(t.productName()).isEqualTo("Milk");
        assertThat(t.requestedBy()).isEqualTo("warehouse");
        verifyNoInteractions(catalog); // name known locally
        verify(events).transfer(eq(WarehouseEventType.TRANSFER_REQUESTED), any(), any(), anyString());
        verify(stockRepo, never()).findForUpdate(anyLong(), anyLong()); // no stock moves on request
    }

    @Test
    void createValidatesUnknownProductsAgainstTheCatalog() {
        when(stockRepo.findProductName(1L, 7L)).thenReturn(Optional.empty());
        when(catalog.requireProductName(7L)).thenThrow(new BadRequestException("Unknown product: 7"));
        assertThatThrownBy(() -> service.create(new CreateTransferRequest(1L, 2L, 7L, 20, null)))
                .isInstanceOf(BadRequestException.class);
        verify(transfers, never()).save(any());
    }

    @Test
    void sameSourceAndDestinationIs400() {
        assertThatThrownBy(() -> service.create(new CreateTransferRequest(1L, 1L, 7L, 5, null)))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(transfers);
    }

    @Test
    void inactiveWarehouseIs409() {
        assertThatThrownBy(() -> service.create(new CreateTransferRequest(1L, 3L, 7L, 5, null)))
                .isInstanceOf(ConflictException.class).hasMessageContaining("inactive");
        assertThatThrownBy(() -> service.create(new CreateTransferRequest(3L, 1L, 7L, 5, null)))
                .isInstanceOf(ConflictException.class);
        verify(transfers, never()).save(any());
    }

    @Test
    void unknownWarehouseIs404() {
        when(warehouses.findById(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.create(new CreateTransferRequest(1L, 9L, 7L, 5, null)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void dispatchDeductsSourceAndGoesInTransit() {
        StockTransfer t = given(transfer(2, TransferStatus.REQUESTED, 1, 2, 7, 20));
        WarehouseStock source = stock(1, 7, 50);
        when(stockRepo.findForUpdate(1L, 7L)).thenReturn(Optional.of(source));

        TransferResponse result = service.dispatch(2L);

        assertThat(result.status()).isEqualTo(TransferStatus.IN_TRANSIT);
        assertThat(result.dispatchedAt()).isNotNull();
        assertThat(source.getQuantity()).isEqualTo(30);
        verify(events).transfer(eq(WarehouseEventType.TRANSFER_DISPATCHED), eq(t), any(), anyString());
    }

    @Test
    void dispatchWithInsufficientStockIs409AndTransferStaysRequested() {
        StockTransfer t = given(transfer(2, TransferStatus.REQUESTED, 1, 2, 7, 20));
        when(stockRepo.findForUpdate(1L, 7L)).thenReturn(Optional.of(stock(1, 7, 19)));

        assertThatThrownBy(() -> service.dispatch(2L)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("Insufficient");
        assertThat(t.getStatus()).isEqualTo(TransferStatus.REQUESTED);
        verify(transfers, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void cannotDispatchTwice() {
        given(transfer(2, TransferStatus.IN_TRANSIT, 1, 2, 7, 20));
        assertThatThrownBy(() -> service.dispatch(2L)).isInstanceOf(ConflictException.class);
        verify(stockRepo, never()).findForUpdate(anyLong(), anyLong());
    }

    @Test
    void completeAddsToDestinationAndWarnsNearCapacity() {
        StockTransfer t = given(transfer(2, TransferStatus.IN_TRANSIT, 1, 2, 7, 20));
        when(stockRepo.sumQuantity(2L)).thenReturn(75L);
        when(stockRepo.findForUpdate(2L, 7L)).thenReturn(Optional.empty());

        TransferResponse result = service.complete(2L);

        assertThat(result.status()).isEqualTo(TransferStatus.COMPLETED);
        assertThat(result.completedAt()).isNotNull();
        verify(stockRepo).save(org.mockito.ArgumentMatchers.argThat(s -> s.getWarehouseId() == 2L
                && s.getProductId() == 7L && s.getQuantity() == 20));
        verify(events).transfer(eq(WarehouseEventType.TRANSFER_COMPLETED), eq(t),
                org.mockito.ArgumentMatchers.argThat(w -> w.getId() == 2L), anyString());
        verify(events).capacityWarning(org.mockito.ArgumentMatchers.argThat(w -> w.getId() == 2L), eq(95L), any());
    }

    @Test
    void completeOverDestinationCapacityIs409AndStaysInTransit() {
        StockTransfer t = given(transfer(2, TransferStatus.IN_TRANSIT, 1, 2, 7, 20));
        when(stockRepo.sumQuantity(2L)).thenReturn(90L);

        assertThatThrownBy(() -> service.complete(2L)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("capacity");
        assertThat(t.getStatus()).isEqualTo(TransferStatus.IN_TRANSIT);
        verify(stockRepo, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void cannotCompleteARequestedTransfer() {
        given(transfer(2, TransferStatus.REQUESTED, 1, 2, 7, 20));
        assertThatThrownBy(() -> service.complete(2L)).isInstanceOf(ConflictException.class);
        verify(stockRepo, never()).save(any());
    }

    @Test
    void cancelRequestedHasNothingToUndo() {
        given(transfer(2, TransferStatus.REQUESTED, 1, 2, 7, 20));
        assertThat(service.cancel(2L).status()).isEqualTo(TransferStatus.CANCELLED);
        verify(stockRepo, never()).findForUpdate(anyLong(), anyLong());
        verify(stockRepo, never()).save(any());
        verify(events).transfer(eq(WarehouseEventType.TRANSFER_CANCELLED), any(), any(), anyString());
    }

    @Test
    void cancelInTransitReturnsStockToSource() {
        given(transfer(2, TransferStatus.IN_TRANSIT, 1, 2, 7, 20));
        WarehouseStock source = stock(1, 7, 30);
        when(stockRepo.sumQuantity(1L)).thenReturn(30L);
        when(stockRepo.findForUpdate(1L, 7L)).thenReturn(Optional.of(source));

        assertThat(service.cancel(2L).status()).isEqualTo(TransferStatus.CANCELLED);
        assertThat(source.getQuantity()).isEqualTo(50);
        verify(warehouses).findByIdForUpdate(1L);
    }

    @Test
    void cannotCancelCompletedOrCancelled() {
        given(transfer(2, TransferStatus.COMPLETED, 1, 2, 7, 20));
        given(transfer(4, TransferStatus.CANCELLED, 1, 2, 7, 20));
        assertThatThrownBy(() -> service.cancel(2L)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.cancel(4L)).isInstanceOf(ConflictException.class);
        verifyNoInteractions(events);
    }

    @Test
    void unknownTransferIs404() {
        when(transfers.findByIdForUpdate(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.dispatch(99L)).isInstanceOf(ResourceNotFoundException.class);
    }
}
