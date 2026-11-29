package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.InventoryResponse;
import com.example.springapp.dto.StockChangeRequest;
import com.example.springapp.models.Inventory;
import com.example.springapp.service.InventoryService.StockChange;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.util.Arrays;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryControllerTest {

    private static String authz(String methodName) {
        Method method = Arrays.stream(InventoryController.class.getDeclaredMethods())
                .filter(m -> m.getName().equals(methodName)).findFirst().orElseThrow();
        return method.getAnnotation(PreAuthorize.class).value();
    }

    @Test
    void internalEndpointsAreForServicesAndAdminsOnly() {
        assertThat(authz("createInventoryFromProduct")).isEqualTo(Authz.INTERNAL);
        assertThat(authz("voidOperation")).isEqualTo(Authz.INTERNAL);
    }

    @Test
    void theStockLedgerIsStaffOnly() {
        assertThat(authz("getTransactions")).isEqualTo(Authz.STAFF);
    }

    @Test
    void batchSalesRatesUseTheSingleEndpointsAuthorization() {
        assertThat(authz("getSalesRates")).isEqualTo(authz("getSalesRate"));
    }

    @Test
    void everyEndpointIsAuthorized() {
        Arrays.stream(InventoryController.class.getDeclaredMethods())
                .filter(m -> java.lang.reflect.Modifier.isPublic(m.getModifiers()))
                .forEach(m -> assertThat(m.getAnnotation(PreAuthorize.class)).as(m.getName()).isNotNull());
    }

    @Test
    void aReplayedOperationSaysThatNothingChanged() {
        Inventory inventory = new Inventory();
        inventory.setCurrentStock(12);
        StockChangeRequest request = new StockChangeRequest(3, null, null, null, "rsv-1-0");

        InventoryResponse applied = InventoryController.response(new StockChange(inventory, false), request,
                "Stock updated successfully");
        InventoryResponse replayed = InventoryController.response(new StockChange(inventory, true), request,
                "Stock updated successfully");

        assertThat(applied.message()).isEqualTo("Stock updated successfully. New stock: 12");
        assertThat(replayed.message())
                .isEqualTo("Stock operation rsv-1-0 was already applied; nothing changed. Current stock: 12");
        assertThat(replayed.inventory()).isSameAs(inventory);
    }
}
