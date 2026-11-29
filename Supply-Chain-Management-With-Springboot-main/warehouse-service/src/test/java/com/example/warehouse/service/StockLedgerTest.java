package com.example.warehouse.service;

import com.example.common.web.ConflictException;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.domain.WarehouseStock;
import com.example.warehouse.events.WarehouseEventPublisher;
import com.example.warehouse.repository.WarehouseRepository;
import com.example.warehouse.repository.WarehouseStockRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Optional;

import static com.example.warehouse.TestSupport.stock;
import static com.example.warehouse.TestSupport.warehouse;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockLedgerTest {

    @Mock
    private WarehouseRepository warehouses;
    @Mock
    private WarehouseStockRepository stockRepo;
    @Mock
    private WarehouseEventPublisher events;

    private StockLedger ledger;
    private final Warehouse north = warehouse(1, "WH-NORTH", 100, true);

    @BeforeEach
    void setUp() {
        ledger = new StockLedger(warehouses, stockRepo, events, 90);
        lenient().when(stockRepo.save(any(WarehouseStock.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void addCreatesRowWithinCapacity() {
        when(stockRepo.sumQuantity(1L)).thenReturn(40L);
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.empty());

        StockLedger.Added added = ledger.add(north, 5L, "Milk", 60, " A-01 ");

        assertThat(added.stock().getQuantity()).isEqualTo(60);
        assertThat(added.stock().getBinLocation()).isEqualTo("A-01");
        assertThat(added.stock().getProductName()).isEqualTo("Milk");
        assertThat(added.usedAfter()).isEqualTo(100);
    }

    @Test
    void addBeyondCapacityIs409AndNothingSaved() {
        when(stockRepo.sumQuantity(1L)).thenReturn(95L);
        assertThatThrownBy(() -> ledger.add(north, 5L, "Milk", 6, null))
                .isInstanceOf(ConflictException.class).hasMessageContaining("capacity exceeded")
                .hasMessageContaining("available 5");
        verify(stockRepo, never()).save(any());
    }

    @Test
    void addToInactiveWarehouseIs409() {
        Warehouse closed = warehouse(2, "WH-OLD", 100, false);
        assertThatThrownBy(() -> ledger.add(closed, 5L, "Milk", 1, null)).isInstanceOf(ConflictException.class);
        verify(stockRepo, never()).sumQuantity(anyLong());
    }

    @Test
    void addIncrementsExistingRow() {
        when(stockRepo.sumQuantity(1L)).thenReturn(10L);
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 10)));
        assertThat(ledger.add(north, 5L, "Milk", 5, null).stock().getQuantity()).isEqualTo(15);
    }

    @Test
    void removeInsufficientIs409() {
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 3)));
        assertThatThrownBy(() -> ledger.remove(1L, 5L, 4)).isInstanceOf(ConflictException.class)
                .hasMessageContaining("available 3");
        verify(stockRepo, never()).save(any());
    }

    @Test
    void removeUnknownProductIs409() {
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> ledger.remove(1L, 5L, 1)).isInstanceOf(ConflictException.class);
    }

    @Test
    void removeDeducts() {
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 3)));
        assertThat(ledger.remove(1L, 5L, 3).getQuantity()).isZero();
    }

    @Test
    void setQuantityIncreaseIsCapacityChecked() {
        when(stockRepo.findForUpdate(1L, 5L)).thenReturn(Optional.of(stock(1, 5, 10)));
        when(stockRepo.sumQuantity(1L)).thenReturn(95L);
        assertThatThrownBy(() -> ledger.setQuantity(north, 5L, "Milk", 16)).isInstanceOf(ConflictException.class);
        assertThat(ledger.setQuantity(north, 5L, "Milk", 15).getQuantity()).isEqualTo(15);
    }

    @Test
    void setQuantityDecreaseNeedsNoCapacityAndWorksOnInactiveWarehouse() {
        Warehouse closed = warehouse(2, "WH-OLD", 100, false);
        when(stockRepo.findForUpdate(2L, 5L)).thenReturn(Optional.of(stock(2, 5, 10)));
        assertThat(ledger.setQuantity(closed, 5L, "Milk", 0).getQuantity()).isZero();
        verify(stockRepo, never()).sumQuantity(anyLong());
    }

    @Test
    void capacityWarningAtOrAboveNinetyPercent() {
        ledger.warnIfNearCapacity(north, 89);
        verifyNoInteractions(events);
        ledger.warnIfNearCapacity(north, 90);
        verify(events).capacityWarning(north, 90, new BigDecimal("90.00"));
    }

    @Test
    void warningUsesExactComparisonNotRoundedPercent() {
        Warehouse big = warehouse(3, "WH-BIG", 100_000, true);
        ledger.warnIfNearCapacity(big, 89_999); // 89.999% rounds to 90.00 but is below the threshold
        verifyNoInteractions(events);
    }

    @Test
    void utilizationPercentIsRoundedToTwoDecimals() {
        assertThat(StockLedger.utilizationPercent(1, 3)).isEqualTo(new BigDecimal("33.33"));
        assertThat(StockLedger.utilizationPercent(0, 0)).isEqualTo(new BigDecimal("0.00"));
    }
}
