package com.example.warehouse.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.warehouse.domain.WarehouseStock;
import com.example.warehouse.dto.AdjustStockRequest;
import com.example.warehouse.dto.PickStockRequest;
import com.example.warehouse.dto.ReceiveStockRequest;
import com.example.warehouse.dto.StockResponse;
import com.example.warehouse.events.WarehouseEventPublisher;
import com.example.warehouse.repository.WarehouseRepository;
import com.example.warehouse.repository.WarehouseStockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;

import static com.example.warehouse.TestSupport.stock;
import static com.example.warehouse.TestSupport.warehouse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockServiceTest {

    @Mock
    private WarehouseRepository warehouses;
    @Mock
    private WarehouseStockRepository stockRepo;
    @Mock
    private WarehouseEventPublisher events;
    @Mock
    private CatalogService catalog;

    private StockService service;

    @BeforeEach
    void setUp() {
        service = new StockService(new StockLedger(warehouses, stockRepo, events, 90), catalog);
        lenient().when(warehouses.existsById(1L)).thenReturn(true);
        lenient().when(warehouses.findByIdForUpdate(1L)).thenReturn(Optional.of(warehouse(1, "WH-NORTH", 100, true)));
        lenient().when(stockRepo.save(any(WarehouseStock.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void receiveNewProductValidatesWithCatalog() {
        when(stockRepo.findProductName(1L, 5L)).thenReturn(Optional.empty());
        when(catalog.requireProductName(5L)).thenReturn("Milk");
        when(stockRepo.sumQuantity(1L)).thenReturn(0L);
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.empty());

        StockResponse s = service.receive(1L, new ReceiveStockRequest(5L, 10, "A-1"));

        assertThat(s.productName()).isEqualTo("Milk");
        assertThat(s.quantity()).isEqualTo(10);
        assertThat(s.warehouseId()).isEqualTo(1L);
        verifyNoInteractions(events);
    }

    @Test
    void receivePublishesCapacityWarningAtNinetyPercent() {
        when(stockRepo.findProductName(1L, 5L)).thenReturn(Optional.of("Milk"));
        when(stockRepo.sumQuantity(1L)).thenReturn(80L);
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 80)));

        service.receive(1L, new ReceiveStockRequest(5L, 10, null));

        verifyNoInteractions(catalog);
        verify(events).capacityWarning(any(), eq(90L), any());
    }

    @Test
    void receiveOverCapacityIs409() {
        when(stockRepo.findProductName(1L, 5L)).thenReturn(Optional.of("Milk"));
        when(stockRepo.sumQuantity(1L)).thenReturn(95L);
        assertThatThrownBy(() -> service.receive(1L, new ReceiveStockRequest(5L, 10, null)))
                .isInstanceOf(ConflictException.class);
        verify(stockRepo, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void receiveUnknownProductIs400BeforeAnyLock() {
        when(stockRepo.findProductName(1L, 5L)).thenReturn(Optional.empty());
        when(catalog.requireProductName(5L)).thenThrow(new BadRequestException("Unknown product: 5"));
        assertThatThrownBy(() -> service.receive(1L, new ReceiveStockRequest(5L, 10, null)))
                .isInstanceOf(BadRequestException.class);
        verify(warehouses, never()).findByIdForUpdate(anyLong());
    }

    @Test
    void receiveWhenProductServiceDownIs503() {
        when(stockRepo.findProductName(1L, 5L)).thenReturn(Optional.empty());
        when(catalog.requireProductName(5L)).thenThrow(new ServiceUnavailableException("down"));
        assertThatThrownBy(() -> service.receive(1L, new ReceiveStockRequest(5L, 10, null)))
                .isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    void receiveIntoUnknownWarehouseIs404() {
        when(warehouses.existsById(9L)).thenReturn(false);
        assertThatThrownBy(() -> service.receive(9L, new ReceiveStockRequest(5L, 10, null)))
                .isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(catalog);
    }

    @Test
    void pickInsufficientIs409() {
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 2)));
        assertThatThrownBy(() -> service.pick(1L, new PickStockRequest(5L, 3))).isInstanceOf(ConflictException.class);
    }

    @Test
    void pickDeducts() {
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 2)));
        assertThat(service.pick(1L, new PickStockRequest(5L, 2)).quantity()).isZero();
    }

    @Test
    void adjustSetsAbsoluteQuantityWithinCapacity() {
        when(stockRepo.findProductName(1L, 5L)).thenReturn(Optional.of("Milk"));
        // the row holds 10 of the 50 units stored; raising it to 60 fills the warehouse exactly, 61 overflows
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 10)), Optional.of(stock(1, 5, 10)));
        when(stockRepo.sumQuantity(1L)).thenReturn(50L);
        assertThat(service.adjust(1L, new AdjustStockRequest(5L, 60, "cycle count")).quantity()).isEqualTo(60);
        assertThatThrownBy(() -> service.adjust(1L, new AdjustStockRequest(5L, 61, "cycle count")))
                .isInstanceOf(ConflictException.class);
    }
}
