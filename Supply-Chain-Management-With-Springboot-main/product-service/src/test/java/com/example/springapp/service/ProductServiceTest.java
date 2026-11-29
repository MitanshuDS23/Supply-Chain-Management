package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProcurementClient;
import com.example.springapp.client.ProcurementClient.OpenPurchaseOrderCount;
import com.example.springapp.dto.ProductCreateRequest;
import com.example.springapp.dto.ProductUpdateRequest;
import com.example.springapp.events.ProductEvent.EventType;
import com.example.springapp.events.ProductEventPublisher;
import com.example.springapp.models.Product;
import com.example.springapp.models.Supplier;
import com.example.springapp.repositories.ProductRepository;
import com.example.springapp.repositories.SupplierRepository;
import feign.FeignException;
import feign.Request;
import feign.RetryableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.PlatformTransactionManager;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    ProductRepository productRepository;
    @Mock
    SupplierRepository supplierRepository;
    @Mock
    InventoryClient inventoryClient;
    @Mock
    ProcurementClient procurementClient;
    @Mock
    ProductEventPublisher eventPublisher;

    ProductService service;

    @BeforeEach
    void setUp() {
        service = new ProductService(productRepository, supplierRepository, inventoryClient, procurementClient,
                eventPublisher, mock(PlatformTransactionManager.class));
    }

    private static Product existing() {
        Product p = new Product();
        p.setId(7L);
        p.setName("Milk");
        p.setPrice(new BigDecimal("2.50"));
        p.setCategory("Dairy");
        p.setDescription("Fresh milk");
        p.setBarcode("111");
        p.setSupplierId("SUP-1001");
        p.setSupplierName("Acme");
        p.setQuantity(40);
        return p;
    }

    private static Supplier supplier(String id, String name) {
        Supplier s = Supplier.newSupplier(id);
        s.setName(name);
        return s;
    }

    @Test
    void partialUpdateLeavesNullFieldsUntouched() {
        Product product = existing();
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(productRepository.saveAndFlush(product)).thenReturn(product);

        Product updated = service.updateProduct(7L,
                new ProductUpdateRequest(null, new BigDecimal("3.10"), null, null, null, null, null));

        assertThat(updated.getPrice()).isEqualByComparingTo("3.10");
        assertThat(updated.getName()).isEqualTo("Milk");
        assertThat(updated.getCategory()).isEqualTo("Dairy");
        assertThat(updated.getDescription()).isEqualTo("Fresh milk");
        assertThat(updated.getBarcode()).isEqualTo("111");
        assertThat(updated.getSupplierId()).isEqualTo("SUP-1001");
        assertThat(updated.getSupplierName()).isEqualTo("Acme");
        assertThat(updated.getQuantity()).isEqualTo(40);
        verify(eventPublisher).publish(EventType.UPDATED, product);
        verify(supplierRepository, never()).findByIdForShare(anyString());
    }

    @Test
    void updateWithNewSupplierFillsSupplierName() {
        Product product = existing();
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(productRepository.saveAndFlush(product)).thenReturn(product);
        when(supplierRepository.findByIdForShare("SUP-2000")).thenReturn(Optional.of(supplier("SUP-2000", "Globex")));

        service.updateProduct(7L, new ProductUpdateRequest(null, null, null, null, null, "SUP-2000", null));

        assertThat(product.getSupplierId()).isEqualTo("SUP-2000");
        assertThat(product.getSupplierName()).isEqualTo("Globex");
    }

    @Test
    void updateWithUnknownSupplierIsRejected() {
        when(productRepository.findById(7L)).thenReturn(Optional.of(existing()));
        when(supplierRepository.findByIdForShare("NOPE")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateProduct(7L,
                new ProductUpdateRequest(null, null, null, null, null, "NOPE", null)))
                .isInstanceOf(BadRequestException.class);
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void updateWithBarcodeOfAnotherProductConflicts() {
        when(productRepository.findById(7L)).thenReturn(Optional.of(existing()));
        when(productRepository.existsByBarcodeAndIdNot("222", 7L)).thenReturn(true);

        assertThatThrownBy(() -> service.updateProduct(7L,
                new ProductUpdateRequest(null, null, null, null, "222", null, null)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void updateOfMissingProductIs404() {
        when(productRepository.findById(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.updateProduct(99L,
                new ProductUpdateRequest("x", null, null, null, null, null, null)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void getMissingProductIs404InsteadOfPlaceholder() {
        when(productRepository.findById(5L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getProductById(5L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void createWithoutBarcodeSkipsUniquenessCheckAndProvisionsInventoryWithDefaults() {
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(11L);
            return p;
        });

        Product created = service.createProduct(new ProductCreateRequest(" Bread ", new BigDecimal("1.20"),
                "Bakery", null, "  ", null, 80, null, null));

        assertThat(created.getName()).isEqualTo("Bread");
        assertThat(created.getBarcode()).isNull();
        verify(productRepository, never()).existsByBarcode(any());
        InOrder order = inOrder(inventoryClient, eventPublisher);
        order.verify(inventoryClient).createInventoryFromProduct(11L, "Bread", 80, 10, 160);
        order.verify(eventPublisher).publishCreated(eq(created), anyInt(), anyInt(), anyInt());
    }

    @Test
    void createKeepsProductWhenInventoryServiceIsDown() {
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(12L);
            return p;
        });
        doThrow(new RetryableException(503, "Connection refused", feign.Request.HttpMethod.POST, null,
                feign.Request.create(feign.Request.HttpMethod.POST, "/inventory", java.util.Map.of(), null, null, null)))
                .when(inventoryClient).createInventoryFromProduct(anyLong(), anyString(), anyInt(), anyInt(), anyInt());

        Product created = service.createProduct(new ProductCreateRequest("Eggs", new BigDecimal("4.00"),
                null, null, null, null, null, 5, 50));

        assertThat(created.getId()).isEqualTo(12L);
        verify(inventoryClient).createInventoryFromProduct(12L, "Eggs", 0, 5, 50);
        verify(eventPublisher).publishCreated(eq(created), anyInt(), anyInt(), anyInt());
    }

    @Test
    void createWithUnknownSupplierIsRejectedAndNothingSaved() {
        when(supplierRepository.findByIdForShare("SUP-404")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.createProduct(new ProductCreateRequest("Tea", BigDecimal.ONE, null, null,
                null, "SUP-404", 0, null, null))).isInstanceOf(BadRequestException.class);
        verify(productRepository, never()).save(any());
        verify(inventoryClient, never()).createInventoryFromProduct(anyLong(), anyString(), anyInt(), anyInt(), anyInt());
    }

    @Test
    void createWithDuplicateBarcodeConflicts() {
        when(productRepository.existsByBarcode("111")).thenReturn(true);

        assertThatThrownBy(() -> service.createProduct(new ProductCreateRequest("Tea", BigDecimal.ONE, null, null,
                "111", null, 0, null, null))).isInstanceOf(ConflictException.class);
        verify(productRepository, never()).save(any());
    }

    @Test
    void initialStockAboveCapacityIsRejected() {
        assertThatThrownBy(() -> service.createProduct(new ProductCreateRequest("Tea", BigDecimal.ONE, null, null,
                null, null, 60, null, 50))).isInstanceOf(BadRequestException.class);
    }

    @Test
    void defaultCapacityIsAtLeast100AndTwiceTheInitialStock() {
        assertThat(ProductService.defaultCapacity(0)).isEqualTo(100);
        assertThat(ProductService.defaultCapacity(30)).isEqualTo(100);
        assertThat(ProductService.defaultCapacity(80)).isEqualTo(160);
        assertThat(ProductService.defaultCapacity(Integer.MAX_VALUE)).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void updateWithQuantityIsRejectedBecauseStockIsOwnedByInventory() {
        assertThatThrownBy(() -> service.updateProduct(7L,
                new ProductUpdateRequest(null, new BigDecimal("3.10"), null, null, null, null, 500)))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("quantity is managed by inventory-service (use /inventory endpoints)");
        verify(productRepository, never()).findById(any());
        verify(productRepository, never()).saveAndFlush(any());
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void updateNeverChangesTheInitialStockQuantity() {
        Product product = existing();
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(productRepository.saveAndFlush(product)).thenReturn(product);

        Product updated = service.updateProduct(7L,
                new ProductUpdateRequest("Whole milk", null, null, null, null, null, null));

        assertThat(updated.getName()).isEqualTo("Whole milk");
        assertThat(updated.getQuantity()).isEqualTo(40);
    }

    @Test
    void createKeepsQuantityAsInitialStockForTheCreatedEvent() {
        when(productRepository.save(any(Product.class))).thenAnswer(inv -> {
            Product p = inv.getArgument(0);
            p.setId(13L);
            return p;
        });

        Product created = service.createProduct(new ProductCreateRequest("Jam", new BigDecimal("3.00"),
                null, null, null, null, 25, 5, 100));

        assertThat(created.getQuantity()).isEqualTo(25);
        verify(eventPublisher).publishCreated(created, 25, 5, 100);
    }

    @Test
    void deleteWithoutOpenPurchaseOrdersDeletesAndPublishesDeletedEvent() {
        Product product = existing();
        when(productRepository.existsById(7L)).thenReturn(true);
        when(productRepository.findById(7L)).thenReturn(Optional.of(product));
        when(procurementClient.countOpenPurchaseOrders(7L)).thenReturn(new OpenPurchaseOrderCount(7L, 0L));

        service.deleteProduct(7L);

        InOrder order = inOrder(procurementClient, productRepository, eventPublisher);
        order.verify(procurementClient).countOpenPurchaseOrders(7L);
        order.verify(productRepository).delete(product);
        order.verify(eventPublisher).publish(EventType.DELETED, product);
    }

    @Test
    void deleteOfProductOnOpenPurchaseOrdersConflicts() {
        when(productRepository.existsById(7L)).thenReturn(true);
        when(procurementClient.countOpenPurchaseOrders(7L)).thenReturn(new OpenPurchaseOrderCount(7L, 2L));

        assertThatThrownBy(() -> service.deleteProduct(7L))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Product 7 is on 2 open purchase order(s)");
        verify(productRepository, never()).delete(any());
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void deleteFailsClosedWhenProcurementIsUnreachable() {
        when(productRepository.existsById(7L)).thenReturn(true);
        when(procurementClient.countOpenPurchaseOrders(7L)).thenThrow(new RetryableException(-1,
                "Read timed out", Request.HttpMethod.GET, (Date) null, feignRequest()));

        assertThatThrownBy(() -> service.deleteProduct(7L)).isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("procurement-service");
        verify(productRepository, never()).delete(any());
        verify(eventPublisher, never()).publish(any(), any());
    }

    @Test
    void deleteFailsClosedOnAnyProcurementError() {
        when(productRepository.existsById(7L)).thenReturn(true);
        // e.g. the endpoint refusing the call or a 5xx: never treated as "no open purchase orders"
        when(procurementClient.countOpenPurchaseOrders(7L))
                .thenThrow(feignError(403))
                .thenThrow(feignError(500))
                .thenThrow(new IllegalStateException("No instances available for procurement-service"));

        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> service.deleteProduct(7L)).isInstanceOf(ServiceUnavailableException.class);
        }
        verify(productRepository, never()).delete(any());
    }

    @Test
    void deleteFailsClosedOnAnUnusableProcurementAnswer() {
        when(productRepository.existsById(7L)).thenReturn(true);
        when(procurementClient.countOpenPurchaseOrders(7L))
                .thenReturn(null)
                .thenReturn(new OpenPurchaseOrderCount(7L, null))
                .thenReturn(new OpenPurchaseOrderCount(7L, -1L));

        for (int attempt = 0; attempt < 3; attempt++) {
            assertThatThrownBy(() -> service.deleteProduct(7L)).isInstanceOf(ServiceUnavailableException.class);
        }
        verify(productRepository, never()).delete(any());
    }

    @Test
    void deleteOfMissingProductIs404WithoutAskingProcurement() {
        when(productRepository.existsById(99L)).thenReturn(false);

        assertThatThrownBy(() -> service.deleteProduct(99L)).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(procurementClient);
        verify(productRepository, never()).delete(any());
    }

    @Test
    void listsUseValidatedPaging() {
        when(productRepository.findAll(any(Pageable.class))).thenReturn(new PageImpl<>(List.of()));

        service.getAllProducts(2, 25);

        verify(productRepository).findAll(PageRequest.of(2, 25, Sort.by("id")));
    }

    @Test
    void outOfRangePagingIs400BeforeQuerying() {
        assertThatThrownBy(() -> service.getAllProducts(Integer.MAX_VALUE, 2)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getAllProducts(-1, 10)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getProductsByCategory("Dairy", 0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getProductsBySupplier("SUP-1001", 0, 501))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.searchProducts("milk", 1_073_741_824, 2))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(productRepository);
    }

    private static Request feignRequest() {
        return Request.create(Request.HttpMethod.GET, "/purchase-orders/open-count?productId=7", Map.of(), null,
                StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status) {
        return FeignException.errorStatus("ProcurementClient#countOpenPurchaseOrders(Long)",
                feign.Response.builder().status(status).reason("error").request(feignRequest())
                        .headers(Map.of()).body("{\"message\":\"error\"}", StandardCharsets.UTF_8).build());
    }
}
