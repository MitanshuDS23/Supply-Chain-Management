package com.example.springapp.controllers;

import com.example.common.security.JwtService;
import com.example.common.security.SecurityAutoConfiguration;
import com.example.common.web.ErrorResponseAutoConfiguration;
import com.example.common.web.GlobalExceptionHandler;
import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.SalesRateResponse;
import com.example.springapp.dto.VoidOperationResponse;
import com.example.springapp.models.Inventory;
import com.example.springapp.service.InventoryService;
import com.example.springapp.service.StockTransactionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Authorization and validation of the endpoints changed for C1, C6 and C7, through the real scm-common security. */
@WebMvcTest(controllers = InventoryController.class)
@ImportAutoConfiguration({ SecurityAutoConfiguration.class, GlobalExceptionHandler.class,
        ErrorResponseAutoConfiguration.class })
class InventoryControllerSecurityTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JwtService jwtService;
    @MockBean
    InventoryService inventoryService;
    @MockBean
    StockTransactionService transactionService;
    @MockBean
    ProductClient productClient;

    private MockHttpServletRequestBuilder as(String role, MockHttpServletRequestBuilder request) {
        String token = role.equals("SERVICE")
                ? jwtService.generateServiceToken("product-service", "inventory-service")
                : jwtService.generateToken(role.toLowerCase(), role.toLowerCase() + "@scm.local", List.of(role));
        return request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
    }

    private static Inventory inventory() {
        Inventory inventory = new Inventory();
        inventory.setProductId(7L);
        inventory.setCurrentStock(15);
        inventory.setReorderLevel(10);
        inventory.setMaxCapacity(100);
        return inventory;
    }

    @Test
    void createFromProductIsRefusedToStaffWhateverTheParameters() throws Exception {
        mvc.perform(as("MANAGER", post("/inventory/create-from-product"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"productId\":7,\"productName\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(as("WAREHOUSE_STAFF", post("/inventory/create-from-product?productId=7&productName=Bread")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(inventoryService);
    }

    @Test
    void createFromProductAcceptsServiceTokensAndValidatesAfterAuthorization() throws Exception {
        when(inventoryService.createFromProduct(eq(7L), eq("Bread"), eq(5), any(), any())).thenReturn(inventory());

        mvc.perform(as("SERVICE", post("/inventory/create-from-product?productId=7&productName=Bread&initialStock=5")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.inventory.productId").value(7));
        mvc.perform(as("ADMIN", post("/inventory/create-from-product")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.productId").exists())
                .andExpect(jsonPath("$.fieldErrors.productName").exists());
    }

    @Test
    void theStockLedgerIsStaffOnly() throws Exception {
        when(transactionService.getTransactions(7L, 0, 20)).thenReturn(new PageImpl<>(List.of()));

        mvc.perform(as("CUSTOMER", get("/inventory/7/transactions"))).andExpect(status().isForbidden());
        mvc.perform(as("SUPPLIER", get("/inventory/7/transactions"))).andExpect(status().isForbidden());
        mvc.perform(as("FINANCE", get("/inventory/7/transactions"))).andExpect(status().isOk());
    }

    @Test
    void voidIsInternalAndReturnsTheContractBody() throws Exception {
        when(inventoryService.voidOperation("rsv-1-0", 7L))
                .thenReturn(VoidOperationResponse.reversed("rsv-1-0", inventory()));
        String body = "{\"operationId\":\"rsv-1-0\",\"productId\":7}";

        mvc.perform(as("MANAGER", post("/inventory/operations/void")).contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isForbidden());
        mvc.perform(as("SERVICE", post("/inventory/operations/void")).contentType(MediaType.APPLICATION_JSON)
                .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.operationId").value("rsv-1-0"))
                .andExpect(jsonPath("$.status").value("VOIDED"))
                .andExpect(jsonPath("$.applied").value(true))
                .andExpect(jsonPath("$.inventory.currentStock").value(15));
        mvc.perform(as("SERVICE", post("/inventory/operations/void")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"operationId\":\"rsv-1-0\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.productId").exists());
    }

    @Test
    void anInvalidOperationIdIs400() throws Exception {
        mvc.perform(as("WAREHOUSE_STAFF", put("/inventory/reduce/7")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":1,\"operationId\":\"not valid\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.operationId").exists());
        verifyNoInteractions(inventoryService);
    }

    @Test
    void batchSalesRatesForAnyAuthenticatedUserWithAtMost500Ids() throws Exception {
        when(transactionService.getSalesRates(List.of(1L, 2L), 30)).thenReturn(List.of(
                new SalesRateResponse(1L, 30, 60, 2.0), new SalesRateResponse(2L, 30, 0, 0.0)));
        String tooMany = LongStream.rangeClosed(1, 501).mapToObj(Long::toString).collect(Collectors.joining(","));

        mvc.perform(as("CUSTOMER", post("/inventory/sales-rates")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"productIds\":[1,2]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].productId").value(1))
                .andExpect(jsonPath("$[0].days").value(30))
                .andExpect(jsonPath("$[0].totalSold").value(60))
                .andExpect(jsonPath("$[0].dailySalesRate").value(2.0))
                .andExpect(jsonPath("$[1].productId").value(2));
        mvc.perform(as("CUSTOMER", post("/inventory/sales-rates")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"productIds\":[" + tooMany + "],\"days\":30}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/inventory/sales-rates").contentType(MediaType.APPLICATION_JSON)
                .content("{\"productIds\":[1]}"))
                .andExpect(status().isUnauthorized());
        verify(transactionService).getSalesRates(List.of(1L, 2L), 30);
    }

    @Test
    void stockChangesStillWorkWithoutAnOperationId() throws Exception {
        when(inventoryService.reduceStock(anyLong(), any())).thenReturn(new InventoryService.StockChange(inventory(),
                false));

        mvc.perform(as("WAREHOUSE_STAFF", put("/inventory/reduce/7")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"quantity\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Stock updated successfully. New stock: 15"));
        verify(inventoryService).reduceStock(eq(7L), argThat(request -> request.operationId() == null));
    }
}
