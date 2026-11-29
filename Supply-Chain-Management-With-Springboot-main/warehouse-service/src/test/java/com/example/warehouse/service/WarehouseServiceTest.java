package com.example.warehouse.service;

import com.example.common.web.ConflictException;
import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.dto.CreateWarehouseRequest;
import com.example.warehouse.dto.UpdateWarehouseRequest;
import com.example.warehouse.dto.UtilizationResponse;
import com.example.warehouse.dto.WarehouseResponse;
import com.example.warehouse.events.WarehouseEventPublisher;
import com.example.warehouse.repository.StockTransferRepository;
import com.example.warehouse.repository.WarehouseRepository;
import com.example.warehouse.repository.WarehouseStockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static com.example.warehouse.TestSupport.warehouse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WarehouseServiceTest {

    @Mock
    private WarehouseRepository warehouses;
    @Mock
    private WarehouseStockRepository stockRepo;
    @Mock
    private StockTransferRepository transfers;
    @Mock
    private WarehouseEventPublisher events;

    private WarehouseService service;
    private Warehouse north;

    @BeforeEach
    void setUp() {
        service = new WarehouseService(warehouses, stockRepo, transfers, new StockLedger(warehouses, stockRepo, events, 90));
        north = warehouse(1, "WH-NORTH", 100, true);
        lenient().when(warehouses.findByIdForUpdate(1L)).thenReturn(Optional.of(north));
        lenient().when(warehouses.findById(1L)).thenReturn(Optional.of(north));
        lenient().when(warehouses.save(any(Warehouse.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void createNormalizesCodeAndActivates() {
        WarehouseResponse w = service.create(new CreateWarehouseRequest(" wh-east ", "East", null, "Pune", "IN", 500, "manager"));
        assertThat(w.code()).isEqualTo("WH-EAST");
        assertThat(w.active()).isTrue();
        assertThat(w.capacity()).isEqualTo(500);
    }

    @Test
    void duplicateCodeIs409() {
        when(warehouses.existsByCode("WH-NORTH")).thenReturn(true);
        assertThatThrownBy(() -> service.create(new CreateWarehouseRequest("wh-north", "North", null, null, null, 10, null)))
                .isInstanceOf(ConflictException.class);
        verify(warehouses, never()).save(any());
    }

    @Test
    void renamingToAnExistingCodeIs409() {
        when(warehouses.existsByCodeAndIdNot("WH-SOUTH", 1L)).thenReturn(true);
        assertThatThrownBy(() -> service.update(1L, new UpdateWarehouseRequest("WH-SOUTH", null, null, null, null, null, null, null)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void deactivateWithStockLeftIs409() {
        when(stockRepo.sumQuantity(1L)).thenReturn(3L);
        assertThatThrownBy(() -> service.deactivate(1L)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("3 units");
        assertThat(north.isActive()).isTrue();
    }

    @Test
    void deactivateWithOpenTransfersIs409() {
        when(stockRepo.sumQuantity(1L)).thenReturn(0L);
        when(transfers.existsForWarehouseInStatus(1L, TransferStatus.OPEN)).thenReturn(true);
        assertThatThrownBy(() -> service.deactivate(1L)).isInstanceOf(ConflictException.class);
        assertThat(north.isActive()).isTrue();
    }

    @Test
    void deactivateEmptyWarehouse() {
        when(stockRepo.sumQuantity(1L)).thenReturn(0L);
        when(transfers.existsForWarehouseInStatus(1L, TransferStatus.OPEN)).thenReturn(false);
        assertThat(service.deactivate(1L).active()).isFalse();
    }

    @Test
    void updateActiveFalseFollowsDeactivationRules() {
        when(stockRepo.sumQuantity(1L)).thenReturn(1L);
        assertThatThrownBy(() -> service.update(1L, new UpdateWarehouseRequest(null, null, null, null, null, null, null, false)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void capacityCannotDropBelowStoredStock() {
        when(stockRepo.sumQuantity(1L)).thenReturn(60L);
        assertThatThrownBy(() -> service.update(1L, new UpdateWarehouseRequest(null, null, null, null, null, 59, null, null)))
                .isInstanceOf(ConflictException.class);
        assertThat(service.update(1L, new UpdateWarehouseRequest(null, null, null, null, null, 60, null, null)).capacity())
                .isEqualTo(60);
    }

    @Test
    void utilization() {
        when(stockRepo.sumQuantity(1L)).thenReturn(45L);
        UtilizationResponse u = service.utilization(1L);
        assertThat(u.capacity()).isEqualTo(100);
        assertThat(u.used()).isEqualTo(45);
        assertThat(u.available()).isEqualTo(55);
        assertThat(u.utilizationPercent()).isEqualTo(new BigDecimal("45.00"));
    }
}
