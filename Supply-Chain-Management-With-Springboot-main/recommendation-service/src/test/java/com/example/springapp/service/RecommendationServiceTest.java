package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.InventoryDTO;
import com.example.springapp.dto.ProductDTO;
import com.example.springapp.dto.RecommendationSummary;
import com.example.springapp.dto.SalesRateDTO;
import com.example.springapp.dto.SalesRatesRequest;
import com.example.springapp.models.StockRecommendation;
import com.example.springapp.models.UrgencyLevel;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

import static com.example.springapp.service.RecommendationCalculator.NO_STOCKOUT_FORECAST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RecommendationServiceTest {

    @Mock
    InventoryClient inventoryClient;
    @Mock
    ProductClient productClient;

    final AtomicLong now = new AtomicLong(1_000_000);
    RecommendationService service;

    @BeforeEach
    void setUp() {
        CatalogLookups lookups = new CatalogLookups(productClient, inventoryClient, now::get);
        service = new RecommendationService(inventoryClient, lookups, new TopProductsTracker());
        when(inventoryClient.getSalesRates(any())).thenReturn(List.of()); // no sales history by default
        when(productClient.getProductById(anyLong()))
                .thenAnswer(inv -> new ProductDTO(inv.getArgument(0), "P", "SUP-1", "Acme"));
    }

    @Test
    void recommendsItemsAtOrBelowReorderLevelSortedByUrgency() {
        inventory(
                inv(1L, 40, 100, 500, null),   // 40% -> HIGH
                inv(2L, 0, 10, 100, null),     // out of stock -> CRITICAL
                inv(3L, 20, 10, 100, null),    // above reorder level -> excluded
                inv(4L, 90, 100, 300, null),   // 90% -> MEDIUM
                inv(5L, 0, 0, 50, null),       // reorder level 0 -> CRITICAL, no division by zero
                inv(6L, null, null, null, null)); // all nulls -> treated as 0

        List<StockRecommendation> recs = service.getStockRecommendations();

        assertThat(recs).extracting(StockRecommendation::getProductId).containsExactly(2L, 5L, 6L, 1L, 4L);
        assertThat(recs).extracting(StockRecommendation::getUrgencyLevel).containsExactly(UrgencyLevel.CRITICAL,
                UrgencyLevel.CRITICAL, UrgencyLevel.CRITICAL, UrgencyLevel.HIGH, UrgencyLevel.MEDIUM);
        StockRecommendation high = recs.get(3);
        assertThat(high.getRecommendedQuantity()).isEqualTo(460);
        assertThat(high.getMaxCapacity()).isEqualTo(500);
        assertThat(high.getDaysUntilStockout()).isEqualTo(NO_STOCKOUT_FORECAST);
        assertThat(high.getDailySalesRate()).isZero();
        assertThat(high.getSupplierId()).isEqualTo("SUP-1");
        assertThat(high.getSupplierName()).isEqualTo("Acme");
        assertThat(recs.get(2).getRecommendedQuantity()).isZero();
    }

    @Test
    void usesThirtyDaySalesRateAndFallsBackToAverageConsumption() {
        inventory(inv(1L, 60, 100, 200, 1.0), inv(2L, 60, 100, 200, 30.0));
        doReturn(List.of(new SalesRateDTO(1L, 30, 600L, 20.0), new SalesRateDTO(2L, 30, 0L, 0.0)))
                .when(inventoryClient).getSalesRates(any());

        List<StockRecommendation> recs = service.getStockRecommendations();

        StockRecommendation fromSales = recs.stream().filter(r -> r.getProductId() == 1L).findFirst().orElseThrow();
        assertThat(fromSales.getDailySalesRate()).isEqualTo(20.0);
        assertThat(fromSales.getDaysUntilStockout()).isEqualTo(3);
        assertThat(fromSales.getUrgencyLevel()).isEqualTo(UrgencyLevel.CRITICAL);

        StockRecommendation fromConsumption = recs.stream().filter(r -> r.getProductId() == 2L).findFirst().orElseThrow();
        assertThat(fromConsumption.getDailySalesRate()).isEqualTo(30.0);
        assertThat(fromConsumption.getDaysUntilStockout()).isEqualTo(2);
    }

    @Test
    void productServiceOutageDegradesGracefullyAndBacksOff() {
        inventory(inv(1L, 0, 10, 100, null), inv(2L, 1, 10, 100, null), inv(3L, 2, 10, 100, null));
        doThrow(feignError(503)).when(productClient).getProductById(anyLong());

        List<StockRecommendation> recs = service.getStockRecommendations();

        assertThat(recs).hasSize(3).allSatisfy(r -> {
            assertThat(r.getSupplierId()).isNull();
            assertThat(r.getSupplierName()).isNull();
        });
        verify(productClient, times(1)).getProductById(anyLong());

        now.addAndGet(CatalogLookups.BACKOFF_MS + 1);
        service.getStockRecommendations();
        verify(productClient, times(2)).getProductById(anyLong());
    }

    @Test
    void inventoryOutageIs503() {
        when(inventoryClient.getAllInventory(anyInt(), anyInt())).thenThrow(feignError(503));
        assertThatThrownBy(() -> service.getStockRecommendations()).isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    void readsAllPagesAndStopsWhenPagingIsIgnored() {
        when(inventoryClient.getAllInventory(0, RecommendationService.INVENTORY_PAGE_SIZE))
                .thenReturn(List.of(inv(1L, 0, 10, 10, null)));
        when(inventoryClient.getAllInventory(1, RecommendationService.INVENTORY_PAGE_SIZE))
                .thenReturn(List.of(inv(2L, 0, 10, 10, null)));
        when(inventoryClient.getAllInventory(2, RecommendationService.INVENTORY_PAGE_SIZE))
                .thenReturn(List.of(inv(2L, 0, 10, 10, null)));

        assertThat(service.fetchAllInventory()).extracting(InventoryDTO::getProductId).containsExactly(1L, 2L);
        verify(inventoryClient, times(3)).getAllInventory(anyInt(), anyInt());
    }

    @Test
    void singleProductRecommendation() {
        when(inventoryClient.getInventoryByProductId(1L)).thenReturn(inv(1L, 3, 10, 50, null));
        when(inventoryClient.getInventoryByProductId(2L)).thenReturn(inv(2L, 30, 10, 50, null));
        when(inventoryClient.getInventoryByProductId(3L)).thenThrow(feignError(404));
        when(inventoryClient.getInventoryByProductId(4L)).thenThrow(feignError(500));

        StockRecommendation rec = service.getRecommendationForProduct(1L);
        assertThat(rec.getUrgencyLevel()).isEqualTo(UrgencyLevel.HIGH);
        assertThat(rec.getRecommendedQuantity()).isEqualTo(47);

        assertThatThrownBy(() -> service.getRecommendationForProduct(2L)).isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("No recommendation needed");
        assertThatThrownBy(() -> service.getRecommendationForProduct(3L)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getRecommendationForProduct(4L)).isInstanceOf(ServiceUnavailableException.class);
    }

    @Test
    void alertsSummaryAndThreshold() {
        inventory(inv(1L, 0, 10, 100, null), inv(2L, 4, 10, 100, null), inv(3L, 8, 10, 100, null),
                inv(4L, 50, 10, 100, null));

        assertThat(service.getAlerts()).extracting(StockRecommendation::getProductId).containsExactly(1L, 2L);
        assertThat(service.getSummary()).isEqualTo(new RecommendationSummary(3, 1, 1, 1));
        assertThat(service.getByThreshold(50)).extracting(StockRecommendation::getProductId).containsExactly(1L, 2L);
        assertThat(service.getByThreshold(0)).extracting(StockRecommendation::getProductId).containsExactly(1L);
    }

    @Test
    void invalidParametersAre400() {
        assertThatThrownBy(() -> service.getByThreshold(-1)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getByThreshold(101)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getByThreshold(Double.NaN)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTopProducts(0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getTopProducts(101)).isInstanceOf(BadRequestException.class);
        assertThat(service.getTopProducts(10)).isEmpty();
    }

    @Test
    void fetchesTheSalesRatesOfARunInOneBatchCall() {
        inventory(inv(1L, 5, 10, 100, null), inv(2L, 0, 10, 100, null), inv(3L, 50, 10, 100, null),
                inv(4L, 9, 10, 100, null));

        service.getStockRecommendations();

        assertThat(salesRateRequests()).containsExactly(new SalesRatesRequest(List.of(1L, 2L, 4L), 30));
    }

    @Test
    void salesRatesAreCachedForAboutAMinute() {
        inventory(inv(1L, 5, 10, 100, null), inv(2L, 0, 10, 100, null));
        doReturn(List.of(new SalesRateDTO(1L, 30, 30L, 1.0))).when(inventoryClient).getSalesRates(any());

        service.getStockRecommendations();
        service.getSummary();
        now.addAndGet(CatalogLookups.SALES_RATE_TTL_MS - 1);
        StockRecommendation cached = service.getStockRecommendations().stream()
                .filter(r -> r.getProductId() == 1L).findFirst().orElseThrow();
        verify(inventoryClient, times(1)).getSalesRates(any());
        assertThat(cached.getDailySalesRate()).isEqualTo(1.0);

        now.addAndGet(2);
        service.getStockRecommendations();
        verify(inventoryClient, times(2)).getSalesRates(any());
    }

    @Test
    void aFailedSalesRateCallFallsBackToAverageConsumptionAndBacksOff() {
        inventory(inv(1L, 60, 100, 200, 30.0), inv(2L, 5, 10, 100, null));
        doThrow(feignError(503)).when(inventoryClient).getSalesRates(any());

        List<StockRecommendation> recs = service.getStockRecommendations();

        assertThat(recs).hasSize(2);
        StockRecommendation fromConsumption = recs.stream().filter(r -> r.getProductId() == 1L).findFirst()
                .orElseThrow();
        assertThat(fromConsumption.getDailySalesRate()).isEqualTo(30.0);
        assertThat(fromConsumption.getDaysUntilStockout()).isEqualTo(2);
        StockRecommendation noRate = recs.stream().filter(r -> r.getProductId() == 2L).findFirst().orElseThrow();
        assertThat(noRate.getDaysUntilStockout()).isEqualTo(NO_STOCKOUT_FORECAST);

        service.getStockRecommendations();
        verify(inventoryClient, times(1)).getSalesRates(any());

        now.addAndGet(CatalogLookups.BACKOFF_MS + 1);
        service.getStockRecommendations();
        verify(inventoryClient, times(2)).getSalesRates(any());
    }

    @Test
    void aClientErrorFromTheBatchEndpointAlsoFallsBackToAverageConsumption() {
        inventory(inv(1L, 60, 100, 200, 30.0));
        doThrow(feignError(404)).when(inventoryClient).getSalesRates(any());

        assertThat(service.getStockRecommendations()).singleElement()
                .satisfies(r -> assertThat(r.getDailySalesRate()).isEqualTo(30.0));
    }

    @Test
    void largeRunsAreSplitIntoCallsOfAtMost500Ids() {
        inventory(LongStream.rangeClosed(1, 1201).mapToObj(id -> inv(id, 0, 10, 100, null))
                .toArray(InventoryDTO[]::new));

        assertThat(service.getStockRecommendations()).hasSize(1201);

        assertThat(salesRateRequests()).extracting(r -> r.productIds().size()).containsExactly(500, 500, 201);
        assertThat(salesRateRequests().get(2).productIds()).startsWith(1001L).endsWith(1201L);
    }

    @Test
    void singleProductRecommendationUsesTheBatchLookup() {
        when(inventoryClient.getInventoryByProductId(1L)).thenReturn(inv(1L, 6, 10, 50, null));
        doReturn(List.of(new SalesRateDTO(1L, 30, 90L, 3.0))).when(inventoryClient).getSalesRates(any());

        StockRecommendation rec = service.getRecommendationForProduct(1L);

        assertThat(rec.getDailySalesRate()).isEqualTo(3.0);
        assertThat(rec.getDaysUntilStockout()).isEqualTo(2);
        assertThat(salesRateRequests()).containsExactly(new SalesRatesRequest(List.of(1L), 30));
    }

    @Test
    void noSalesRateCallWithoutLowStockItems() {
        inventory(inv(1L, 50, 10, 100, null));

        assertThat(service.getStockRecommendations()).isEmpty();
        verify(inventoryClient, never()).getSalesRates(any());
    }

    private List<SalesRatesRequest> salesRateRequests() {
        ArgumentCaptor<SalesRatesRequest> captor = ArgumentCaptor.forClass(SalesRatesRequest.class);
        verify(inventoryClient, org.mockito.Mockito.atLeastOnce()).getSalesRates(captor.capture());
        return captor.getAllValues();
    }

    private void inventory(InventoryDTO... items) {
        when(inventoryClient.getAllInventory(0, RecommendationService.INVENTORY_PAGE_SIZE)).thenReturn(List.of(items));
        when(inventoryClient.getAllInventory(1, RecommendationService.INVENTORY_PAGE_SIZE)).thenReturn(List.of());
    }

    private static InventoryDTO inv(Long productId, Integer stock, Integer reorder, Integer max, Double consumption) {
        return InventoryDTO.builder().productId(productId).productName("Product " + productId).currentStock(stock)
                .reorderLevel(reorder).maxCapacity(max).averageDailyConsumption(consumption).build();
    }

    private static FeignException feignError(int status) {
        Request request = Request.create(Request.HttpMethod.GET, "http://svc/x", Map.of(), null,
                StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(status).reason("error").request(request).headers(Map.of())
                .body("{\"message\":\"boom\"}", StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("Client#call", response);
    }
}
