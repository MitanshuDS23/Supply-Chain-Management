package com.example.springapp.consumers;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.ProductSummary;
import com.example.springapp.events.ProductEvent;
import com.example.springapp.events.ProductEvent.EventType;
import com.example.springapp.service.InventoryService;
import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * product-events are checked with product-service before inventory acts (R-SEC3 / P6): CREATED and UPDATED take
 * the product's name and initial stock from product-service, DELETED only acts once product-service answers 404.
 */
@ExtendWith(MockitoExtension.class)
class ProductEventConsumerTest {

    @Mock
    private InventoryService inventoryService;
    @Mock
    private ProductClient productClient;
    @InjectMocks
    private ProductEventConsumer consumer;

    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void captureLogs() {
        logs = new ListAppender<>();
        logs.start();
        consumerLogger().addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        consumerLogger().detachAppender(logs);
    }

    private static ch.qos.logback.classic.Logger consumerLogger() {
        return (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ProductEventConsumer.class);
    }

    private void assertWarned(String message) {
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).isEqualTo(message);
        });
    }

    // ------------------------------------------------------------ fixtures

    private static ProductEvent event(EventType type, long productId, String name) {
        return event(type, productId, name, null, null, null);
    }

    private static ProductEvent event(EventType type, long productId, String name, Integer initialStock,
            Integer reorderLevel, Integer maxCapacity) {
        return new ProductEvent(type, productId, name, "Dairy", new BigDecimal("2.50"), "SUP-1001", initialStock,
                reorderLevel, maxCapacity, "2026-11-16T10:00:00Z");
    }

    /** What product-service holds for product 7: "Milk", created with an initial stock of 40. */
    private static ProductSummary milk() {
        return new ProductSummary(7L, "Milk", 40);
    }

    private static Request getProduct7() {
        return Request.create(Request.HttpMethod.GET, "http://product-service/products/7", Map.of(), null,
                StandardCharsets.UTF_8, null);
    }

    private static FeignException productServiceAnswers(int status) {
        Response response = Response.builder().status(status).reason("status " + status).request(getProduct7())
                .headers(Map.of()).body("{\"message\":\"status " + status + "\"}", StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("ProductClient#getProductById(Long)", response);
    }

    private void verifyNothingChanged() {
        verify(inventoryService, never()).createDefaultIfMissing(any(), any(), any(), any(), any());
        verify(inventoryService, never()).syncProductName(any(), any());
        verify(inventoryService, never()).deleteForProduct(any());
    }

    // ------------------------------------------------------------ CREATED

    @Test
    void genuineCreatedEventProvisionsTheMissingRecordFromTheProduct() {
        when(productClient.getProductById(7L)).thenReturn(milk());
        when(inventoryService.createDefaultIfMissing(7L, "Milk", 40, 12, 150)).thenReturn(true);

        consumer.on(event(EventType.CREATED, 7, "Milk", 40, 12, 150));

        // reorder level and capacity are checked by the service, which falls back to defaults if they are invalid
        verify(inventoryService).createDefaultIfMissing(7L, "Milk", 40, 12, 150);
    }

    @Test
    void forgedCreatedEventForAnUnknownProductCreatesNothing() {
        when(productClient.getProductById(7L)).thenThrow(productServiceAnswers(404));

        assertThatCode(() -> consumer.on(event(EventType.CREATED, 7, "Ghost", 99999, 1, 200000)))
                .doesNotThrowAnyException();

        verifyNothingChanged();
        assertWarned("CREATED event for unknown product 7 ignored");
    }

    @Test
    void forgedCreatedEventGetsTheProductsNameAndInitialStockInsteadOfItsOwn() {
        when(productClient.getProductById(7L)).thenReturn(milk());

        consumer.on(event(EventType.CREATED, 7, "Forged", 99999, 12, 200000));

        verify(inventoryService).createDefaultIfMissing(7L, "Milk", 40, 12, 200000);
    }

    @Test
    void productWithoutInitialQuantityStartsAtZero() {
        when(productClient.getProductById(7L)).thenReturn(new ProductSummary(7L, "Milk", null));

        consumer.on(event(EventType.CREATED, 7, "Milk", 25, null, null));

        verify(inventoryService).createDefaultIfMissing(7L, "Milk", 0, null, null);
    }

    @Test
    void createdEventForAnExistingRecordDoesNotAskProductService() {
        when(inventoryService.hasInventory(7L)).thenReturn(true);

        consumer.on(event(EventType.CREATED, 7, "Milk", 40, 12, 150));

        verifyNoInteractions(productClient);
        verifyNothingChanged();
    }

    @Test
    void createdEventRacingTheDirectCreationCountsAsDone() {
        when(productClient.getProductById(7L)).thenReturn(milk());
        when(inventoryService.createDefaultIfMissing(7L, "Milk", 40, null, null))
                .thenThrow(new DataIntegrityViolationException("Duplicate entry '7' for key 'inventory.product_id'"));

        assertThatCode(() -> consumer.on(event(EventType.CREATED, 7, "Milk"))).doesNotThrowAnyException();
    }

    // ------------------------------------------------------------ UPDATED

    @Test
    void genuineUpdatedEventSyncsTheProductsName() {
        when(productClient.getProductById(7L)).thenReturn(new ProductSummary(7L, "Whole Milk", 40));

        consumer.on(event(EventType.UPDATED, 7, "Whole Milk"));

        verify(inventoryService).syncProductName(7L, "Whole Milk");
    }

    @Test
    void forgedUpdatedEventNameIsIgnoredInFavourOfTheFetchedName() {
        when(productClient.getProductById(7L)).thenReturn(milk());

        consumer.on(event(EventType.UPDATED, 7, "Forged name"));

        verify(inventoryService).syncProductName(7L, "Milk");
    }

    @Test
    void forgedUpdatedEventForAnUnknownProductChangesNothing() {
        when(productClient.getProductById(7L)).thenThrow(productServiceAnswers(404));

        assertThatCode(() -> consumer.on(event(EventType.UPDATED, 7, "Forged name"))).doesNotThrowAnyException();

        verifyNothingChanged();
        assertWarned("UPDATED event for unknown product 7 ignored");
    }

    // ------------------------------------------------------------ DELETED

    @Test
    void deletedEventRemovesTheStockRecordOnceProductServiceAnswers404() {
        when(productClient.getProductById(7L)).thenThrow(productServiceAnswers(404));
        when(inventoryService.deleteForProduct(7L)).thenReturn(true);

        consumer.on(event(EventType.DELETED, 7, "Milk"));

        verify(inventoryService).deleteForProduct(7L);
    }

    @Test
    void forgedDeletedEventForAProductThatStillExistsChangesNothing() {
        when(productClient.getProductById(7L)).thenReturn(milk());

        consumer.on(event(EventType.DELETED, 7, "Milk"));

        verifyNoInteractions(inventoryService);
        assertWarned("DELETED event for product 7 ignored: product-service still has the product");
    }

    // ------------------------------------------------------------ product-service unavailable: retried

    @ParameterizedTest(name = "{0} while product-service answers {1}")
    @CsvSource({"CREATED, 500", "CREATED, 503", "UPDATED, 500", "UPDATED, 503", "DELETED, 500", "DELETED, 503",
            "DELETED, 401", "DELETED, 403"})
    void otherProductServiceAnswersPropagateSoTheRecordIsRetried(EventType type, int status) {
        when(productClient.getProductById(7L)).thenThrow(productServiceAnswers(status));

        assertThatThrownBy(() -> consumer.on(event(type, 7, "Milk", 40, null, null)))
                .isInstanceOf(FeignException.class)
                .isNotInstanceOf(FeignException.NotFound.class);
        verifyNothingChanged();
    }

    @ParameterizedTest
    @EnumSource(value = EventType.class, names = {"CREATED", "UPDATED", "DELETED"})
    void unreachableProductServicePropagatesSoTheRecordIsRetried(EventType type) {
        RetryableException timeout = new RetryableException(-1, "connect timed out executing GET "
                + "http://product-service/products/7", Request.HttpMethod.GET, (Date) null, getProduct7());
        when(productClient.getProductById(7L)).thenThrow(timeout);

        assertThatThrownBy(() -> consumer.on(event(type, 7, "Milk"))).isSameAs(timeout);
        verifyNothingChanged();
    }
}
