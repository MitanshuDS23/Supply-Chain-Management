package com.example.warehouse.web;

import com.example.warehouse.dto.CreateWarehouseRequest;
import com.example.warehouse.dto.UpdateWarehouseRequest;
import com.example.warehouse.dto.WarehouseResponse;
import com.example.warehouse.service.StockService;
import com.example.warehouse.service.WarehouseService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/** CC-2: warehouse create/update/delete answer {message, warehouse}. */
@ExtendWith(MockitoExtension.class)
class WarehouseControllerTest {

    @Mock
    private WarehouseService warehouseService;
    @Mock
    private StockService stockService;

    private WarehouseController controller;

    @BeforeEach
    void setUp() {
        controller = new WarehouseController(warehouseService, stockService);
    }

    private static WarehouseResponse warehouse(boolean active) {
        return new WarehouseResponse(11L, "WH-EAST", "East", null, "Pune", "IN", 500, "manager", active,
                Instant.parse("2026-11-16T09:00:00Z"));
    }

    @Test
    void createReturns201WithMessageAndWarehouse() {
        WarehouseResponse w = warehouse(true);
        when(warehouseService.create(any())).thenReturn(w);

        ResponseEntity<Map<String, Object>> r = controller.create(
                new CreateWarehouseRequest("wh-east", "East", null, "Pune", "IN", 500, "manager"));

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r.getBody()).containsExactly(entry("message", "Warehouse WH-EAST created"), entry("warehouse", w));
    }

    @Test
    void updateReturnsMessageAndWarehouse() {
        WarehouseResponse w = warehouse(true);
        when(warehouseService.update(eq(11L), any())).thenReturn(w);

        assertThat(controller.update(11L, new UpdateWarehouseRequest(null, null, null, "Pune", null, null, null, null)))
                .containsExactly(entry("message", "Warehouse WH-EAST updated"), entry("warehouse", w));
    }

    @Test
    void deleteKeepsItsMessageAndWarehouse() {
        WarehouseResponse w = warehouse(false);
        when(warehouseService.deactivate(11L)).thenReturn(w);

        assertThat(controller.delete(11L))
                .containsExactly(entry("message", "Warehouse WH-EAST deactivated"), entry("warehouse", w));
    }
}
