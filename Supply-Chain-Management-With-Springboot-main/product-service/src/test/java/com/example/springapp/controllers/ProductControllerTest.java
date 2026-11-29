package com.example.springapp.controllers;

import com.example.common.web.GlobalExceptionHandler;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProcurementClient;
import com.example.springapp.client.ProcurementClient.OpenPurchaseOrderCount;
import com.example.springapp.events.ProductEvent.EventType;
import com.example.springapp.events.ProductEventPublisher;
import com.example.springapp.models.Product;
import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import com.example.springapp.service.ProductService;
import feign.Request;
import feign.RetryableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTTP status and body of the product endpoints changed in this round (real service, mocked collaborators). */
class ProductControllerTest {

    private final ProductRepository productRepository = mock(ProductRepository.class);
    private final ProcurementClient procurementClient = mock(ProcurementClient.class);
    private final ProductEventPublisher eventPublisher = mock(ProductEventPublisher.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        ProductService service = new ProductService(productRepository, mock(SupplierRepository.class),
                mock(InventoryClient.class), procurementClient, eventPublisher, mock(PlatformTransactionManager.class));
        mvc = MockMvcBuilders.standaloneSetup(new ProductController(service))
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    private static Product milk() {
        Product p = new Product();
        p.setId(7L);
        p.setName("Milk");
        p.setPrice(new BigDecimal("2.50"));
        p.setQuantity(40);
        return p;
    }

    @Test
    void putWithQuantityIs400PointingToInventory() throws Exception {
        mvc.perform(put("/products/7").contentType(MediaType.APPLICATION_JSON).content("{\"quantity\": 999}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.message")
                        .value("quantity is managed by inventory-service (use /inventory endpoints)"));
        verifyNoInteractions(productRepository);
    }

    @Test
    void putWithoutQuantityUpdatesAndKeepsTheInitialStock() throws Exception {
        Product product = milk();
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(productRepository.saveAndFlush(product)).thenReturn(product);

        mvc.perform(put("/products/7").contentType(MediaType.APPLICATION_JSON).content("{\"price\": 3.10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Product updated successfully"))
                .andExpect(jsonPath("$.product.price").value(3.10))
                .andExpect(jsonPath("$.product.quantity").value(40))
                .andExpect(jsonPath("$.product.version").value(0));
    }

    @Test
    void concurrentlyModifiedProductIs409InsteadOfALostUpdate() throws Exception {
        Product product = milk();
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        // the version check of the UPDATE matched no row: another request changed the product in between
        when(productRepository.saveAndFlush(product))
                .thenThrow(new ObjectOptimisticLockingFailureException(Product.class, 7L));

        mvc.perform(put("/products/7").contentType(MediaType.APPLICATION_JSON).content("{\"name\": \"Whole milk\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("The resource is being modified by another request; please retry"));
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void deleteOfProductOnOpenPurchaseOrdersIs409() throws Exception {
        when(productRepository.existsById(7L)).thenReturn(true);
        when(procurementClient.countOpenPurchaseOrders(7L)).thenReturn(new OpenPurchaseOrderCount(7L, 1L));

        mvc.perform(delete("/products/7"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Product 7 is on 1 open purchase order(s)"));
        verify(productRepository, never()).delete(any());
    }

    @Test
    void deleteWhileProcurementIsDownIs503() throws Exception {
        when(productRepository.existsById(7L)).thenReturn(true);
        when(procurementClient.countOpenPurchaseOrders(7L)).thenThrow(new RetryableException(-1,
                "Connection refused", Request.HttpMethod.GET, (Date) null,
                Request.create(Request.HttpMethod.GET, "/purchase-orders/open-count", Map.of(), null,
                        StandardCharsets.UTF_8, null)));

        mvc.perform(delete("/products/7"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value(503));
        verify(productRepository, never()).delete(any());
    }

    @Test
    void deleteWithoutOpenPurchaseOrdersSucceeds() throws Exception {
        Product product = milk();
        when(productRepository.existsById(7L)).thenReturn(true);
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(procurementClient.countOpenPurchaseOrders(7L)).thenReturn(new OpenPurchaseOrderCount(7L, 0L));

        mvc.perform(delete("/products/7"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.message").value("Product deleted successfully"));
        verify(productRepository).delete(product);
        verify(eventPublisher).publish(EventType.DELETED, product);
    }

    @Test
    void overflowingOrOversizedPagesAre400() throws Exception {
        mvc.perform(get("/products").param("pageNo", "2147483647").param("pageSize", "2"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/products/search").param("keyword", "a").param("pageNo", "1073741824").param("pageSize", "2"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/products/category/Dairy").param("pageSize", "501"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/products/supplier/SUP-1001").param("pageNo", "-1"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(productRepository);
    }
}
