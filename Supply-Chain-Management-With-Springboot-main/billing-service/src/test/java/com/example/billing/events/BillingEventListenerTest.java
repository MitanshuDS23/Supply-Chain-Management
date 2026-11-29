package com.example.billing.events;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.billing.client.OrderClient;
import com.example.billing.client.OrderDto;
import com.example.billing.client.PurchaseOrderClient;
import com.example.billing.client.PurchaseOrderDto;
import com.example.billing.service.InvoiceService;
import com.example.common.web.BadRequestException;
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
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.QueryTimeoutException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.SQLIntegrityConstraintViolationException;
import java.util.Date;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Events are re-checked with the owning service before billing acts (R-SEC3 / P6): a forged event (unknown id, wrong
 * status, another party or amount) changes nothing, a genuine one is billed with the owner's values, and an owner
 * outage propagates so the record is retried.
 */
@ExtendWith(MockitoExtension.class)
class BillingEventListenerTest {

    private static final BigDecimal TOTAL = new BigDecimal("25.00");
    private static final BigDecimal PO_TOTAL = new BigDecimal("500.00");

    @Mock
    private InvoiceService invoiceService;
    @Mock
    private OrderClient orderClient;
    @Mock
    private PurchaseOrderClient purchaseOrderClient;
    @InjectMocks
    private BillingEventListener listener;

    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void captureLogs() {
        logs = new ListAppender<>();
        logs.start();
        listenerLogger().addAppender(logs);
    }

    @AfterEach
    void releaseLogs() {
        listenerLogger().detachAppender(logs);
    }

    private static ch.qos.logback.classic.Logger listenerLogger() {
        return (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(BillingEventListener.class);
    }

    private void assertWarned(String message) {
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.WARN);
            assertThat(e.getFormattedMessage()).isEqualTo(message);
        });
    }

    // ------------------------------------------------------------ fixtures

    private static OrderEvent orderEvent(String type, long orderId, String customerId, BigDecimal total) {
        return new OrderEvent(type, orderId, customerId, type, total);
    }

    /** What order-service holds for order 7: customer "customer", total 25.00. */
    private static OrderDto order7(String status) {
        return new OrderDto(7L, "customer", status, TOTAL);
    }

    private static ProcurementEvent poReceived(String poNumber, String supplierId, BigDecimal total) {
        return new ProcurementEvent("PO_RECEIVED", 3L, poNumber, supplierId, "RECEIVED", total);
    }

    /** What procurement-service holds for PO 3: PO-3, supplier SUP-1001, total 500.00. */
    private static PurchaseOrderDto po3(String status) {
        return new PurchaseOrderDto(3L, "PO-3", "SUP-1001", status, PO_TOTAL);
    }

    private static Request get(String url) {
        return Request.create(Request.HttpMethod.GET, url, Map.of(), null, StandardCharsets.UTF_8, null);
    }

    private static FeignException ownerAnswers(int status, String url) {
        Response response = Response.builder().status(status).reason("status " + status).request(get(url))
                .headers(Map.of()).body("{\"message\":\"status " + status + "\"}", StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("Client#get(Long)", response);
    }

    private static DataIntegrityViolationException openKeyTaken(String key) {
        return new DataIntegrityViolationException("could not execute statement",
                new SQLIntegrityConstraintViolationException(
                        "Duplicate entry '" + key + "' for key 'invoices.uk_invoice_open_key'", "23000", 1062));
    }

    private void verifyNoInvoiceChanged() {
        verify(invoiceService, never()).createSalesInvoiceForOrder(any(), any(), any());
        verify(invoiceService, never()).cancelSalesInvoicesForCancelledOrder(any());
        verify(invoiceService, never()).createPurchaseInvoiceForPurchaseOrder(any(), any(), any(), any());
    }

    // ------------------------------------------------------------ genuine events

    @Test
    void confirmedOrderIsInvoicedWithOrderServicesCustomerAndTotal() {
        when(orderClient.getOrder(7L)).thenReturn(order7("CONFIRMED"));

        // same customer in another casing, same total at another scale: the event agrees with the record
        listener.onOrderEvent(orderEvent("CONFIRMED", 7, "Customer", new BigDecimal("25.0")));

        verify(invoiceService).createSalesInvoiceForOrder(7L, "customer", TOTAL);
    }

    @ParameterizedTest(name = "order already {0}")
    @ValueSource(strings = {"SHIPPED", "DELIVERED", "shipped"})
    void orderThatMovedOnSinceItWasConfirmedIsStillInvoiced(String status) {
        when(orderClient.getOrder(7L)).thenReturn(order7(status));

        listener.onOrderEvent(orderEvent("CONFIRMED", 7, "customer", TOTAL));

        verify(invoiceService).createSalesInvoiceForOrder(7L, "customer", TOTAL);
    }

    @Test
    void eventThatNamesNoCustomerOrTotalIsInvoicedWithOrderServicesValues() {
        when(orderClient.getOrder(7L)).thenReturn(order7("CONFIRMED"));

        listener.onOrderEvent(new OrderEvent(null, 7L, null, "CONFIRMED", null)); // status-only producer

        verify(invoiceService).createSalesInvoiceForOrder(7L, "customer", TOTAL);
    }

    @Test
    void cancelledOrderCancelsItsInvoice() {
        when(invoiceService.hasOpenSalesInvoiceForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L)).thenReturn(order7("CANCELLED"));

        listener.onOrderEvent(orderEvent("CANCELLED", 7, "customer", TOTAL));

        verify(invoiceService).cancelSalesInvoicesForCancelledOrder(7L);
    }

    @Test
    void receivedPurchaseOrderIsInvoicedWithProcurementsNumberSupplierAndTotal() {
        when(purchaseOrderClient.getPurchaseOrder(3L)).thenReturn(po3("RECEIVED"));

        listener.onProcurementEvent(poReceived("po-3", "sup-1001", new BigDecimal("500")));

        verify(invoiceService).createPurchaseInvoiceForPurchaseOrder(3L, "PO-3", "SUP-1001", PO_TOTAL);
    }

    // ------------------------------------------------------------ forged events change nothing

    @Test
    void confirmedEventForAnUnknownOrderChangesNothing() {
        when(orderClient.getOrder(8L)).thenThrow(ownerAnswers(404, "http://order-service/orders/8"));

        assertThatCode(() -> listener.onOrderEvent(orderEvent("CONFIRMED", 8, "customer", TOTAL)))
                .doesNotThrowAnyException();

        verifyNoInvoiceChanged();
        assertWarned("CONFIRMED event for unknown order 8 ignored");
    }

    @ParameterizedTest(name = "order-service reports {0}")
    @ValueSource(strings = {"PLACED", "CANCELLED"})
    void confirmedEventForAnOrderThatIsNotConfirmedChangesNothing(String status) {
        when(orderClient.getOrder(7L)).thenReturn(order7(status));

        listener.onOrderEvent(orderEvent("CONFIRMED", 7, "customer", TOTAL));

        verifyNoInvoiceChanged();
        assertWarned("CONFIRMED event for order 7 ignored: order-service reports status " + status);
    }

    @ParameterizedTest(name = "event names customer {0} and total {1}")
    @CsvSource({"mallory, 25.00, customerId", "customer, 1.00, totalAmount", "mallory, 0.01, 'customerId, totalAmount'"})
    void confirmedEventNamingAnotherCustomerOrTotalChangesNothing(String customer, BigDecimal total,
            String differing) {
        when(orderClient.getOrder(7L)).thenReturn(order7("CONFIRMED"));

        listener.onOrderEvent(orderEvent("CONFIRMED", 7, customer, total));

        verifyNoInvoiceChanged();
        assertWarned("CONFIRMED event for order 7 ignored: it disagrees with order-service's record on " + differing);
    }

    @ParameterizedTest(name = "order-service reports {0}")
    @ValueSource(strings = {"PLACED", "CONFIRMED", "SHIPPED", "DELIVERED"})
    void cancelledEventForAnOrderThatIsNotCancelledChangesNothing(String status) {
        when(invoiceService.hasOpenSalesInvoiceForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L)).thenReturn(order7(status));

        listener.onOrderEvent(orderEvent("CANCELLED", 7, "customer", TOTAL));

        verifyNoInvoiceChanged();
        assertWarned("CANCELLED event for order 7 ignored: order-service reports status " + status);
    }

    @Test
    void cancelledEventForAnUnknownOrderOrNamingAnotherCustomerChangesNothing() {
        when(invoiceService.hasOpenSalesInvoiceForOrder(anyLong())).thenReturn(true);
        when(orderClient.getOrder(8L)).thenThrow(ownerAnswers(404, "http://order-service/orders/8"));
        when(orderClient.getOrder(7L)).thenReturn(order7("CANCELLED"));

        listener.onOrderEvent(orderEvent("CANCELLED", 8, "customer", TOTAL));
        listener.onOrderEvent(orderEvent("CANCELLED", 7, "mallory", TOTAL));

        verifyNoInvoiceChanged();
        assertWarned("CANCELLED event for unknown order 8 ignored");
        assertWarned("CANCELLED event for order 7 ignored: it disagrees with order-service's record on customerId");
    }

    @Test
    void poReceivedEventForAnUnknownPurchaseOrderChangesNothing() {
        when(purchaseOrderClient.getPurchaseOrder(3L))
                .thenThrow(ownerAnswers(404, "http://procurement-service/purchase-orders/3"));

        assertThatCode(() -> listener.onProcurementEvent(poReceived("PO-3", "SUP-1001", PO_TOTAL)))
                .doesNotThrowAnyException();

        verifyNoInvoiceChanged();
        assertWarned("PO_RECEIVED event for unknown purchase order 3 ignored");
    }

    @ParameterizedTest(name = "procurement-service reports {0}")
    @ValueSource(strings = {"DRAFT", "APPROVED", "SENT", "PARTIALLY_RECEIVED", "CANCELLED"})
    void poReceivedEventForAPurchaseOrderThatIsNotReceivedChangesNothing(String status) {
        when(purchaseOrderClient.getPurchaseOrder(3L)).thenReturn(po3(status));

        listener.onProcurementEvent(poReceived("PO-3", "SUP-1001", PO_TOTAL));

        verifyNoInvoiceChanged();
        assertWarned("PO_RECEIVED event for purchase order 3 ignored: procurement-service reports status " + status);
    }

    @ParameterizedTest(name = "event names {0}, {1}, {2}")
    @CsvSource({"PO-9, SUP-1001, 500.00, poNumber", "PO-3, SUP-6666, 500.00, supplierId",
            "PO-3, SUP-1001, 1.00, totalAmount"})
    void poReceivedEventNamingAnotherNumberSupplierOrTotalChangesNothing(String poNumber, String supplierId,
            BigDecimal total, String differing) {
        when(purchaseOrderClient.getPurchaseOrder(3L)).thenReturn(po3("RECEIVED"));

        listener.onProcurementEvent(poReceived(poNumber, supplierId, total));

        verifyNoInvoiceChanged();
        assertWarned("PO_RECEIVED event for purchase order 3 ignored: it disagrees with procurement-service's record on "
                + differing);
    }

    // ------------------------------------------------------------ owner unavailable: retried

    @Test
    void ownerOutagesPropagateSoTheRecordIsRetried() {
        FeignException orderServiceDown = ownerAnswers(503, "http://order-service/orders/7");
        RetryableException procurementUnreachable = new RetryableException(-1,
                "connect timed out executing GET http://procurement-service/purchase-orders/3", Request.HttpMethod.GET,
                (Date) null, get("http://procurement-service/purchase-orders/3"));
        when(orderClient.getOrder(7L)).thenThrow(orderServiceDown);
        when(purchaseOrderClient.getPurchaseOrder(3L)).thenThrow(procurementUnreachable);

        assertThatThrownBy(() -> listener.onOrderEvent(orderEvent("CONFIRMED", 7, "customer", TOTAL)))
                .isSameAs(orderServiceDown);
        assertThatThrownBy(() -> listener.onProcurementEvent(poReceived("PO-3", "SUP-1001", PO_TOTAL)))
                .isSameAs(procurementUnreachable);
        verifyNoInvoiceChanged();
    }

    // ------------------------------------------------------------ nothing to do: the owner is not asked

    @Test
    void alreadyInvoicedOrderOrPurchaseOrderIsNotFetchedAgain() {
        when(invoiceService.hasSalesInvoiceForOrder(7L)).thenReturn(true);
        when(invoiceService.hasPurchaseInvoiceForPurchaseOrder(3L)).thenReturn(true);

        listener.onOrderEvent(orderEvent("CONFIRMED", 7, "customer", TOTAL));
        listener.onProcurementEvent(poReceived("PO-3", "SUP-1001", PO_TOTAL));

        verifyNoInteractions(orderClient, purchaseOrderClient);
        verifyNoInvoiceChanged();
    }

    @Test
    void cancelledEventWithoutAnOpenInvoiceDoesNotAskOrderService() {
        listener.onOrderEvent(orderEvent("CANCELLED", 7, "customer", TOTAL));

        verifyNoInteractions(orderClient);
        verifyNoInvoiceChanged();
    }

    @Test
    void eventsBillingDoesNotHandleAreIgnoredWithoutAskingTheOwner() {
        listener.onOrderEvent(orderEvent("SHIPPED", 7, "customer", TOTAL));
        listener.onProcurementEvent(new ProcurementEvent("PO_SENT", 3L, "PO-3", "SUP-1001", "SENT", PO_TOTAL));

        verifyNoInteractions(orderClient, purchaseOrderClient, invoiceService);
    }

    // ------------------------------------------------------------ concurrency and rejections (round 1)

    @Test
    void confirmedOrderRacingAManualInvoiceCountsAsAlreadyInvoiced() {
        when(invoiceService.hasSalesInvoiceForOrder(7L)).thenReturn(false, true);
        when(orderClient.getOrder(7L)).thenReturn(order7("CONFIRMED"));
        when(invoiceService.createSalesInvoiceForOrder(7L, "customer", TOTAL))
                .thenThrow(openKeyTaken("SALES:ORDER:7"));

        // swallowed: the record is not retried
        assertThatCode(() -> listener.onOrderEvent(orderEvent("CONFIRMED", 7, "customer", TOTAL)))
                .doesNotThrowAnyException();
        verify(invoiceService, times(2)).hasSalesInvoiceForOrder(7L);
    }

    @Test
    void receivedPurchaseOrderRacingAManualInvoiceCountsAsAlreadyInvoiced() {
        when(invoiceService.hasPurchaseInvoiceForPurchaseOrder(3L)).thenReturn(false, true);
        when(purchaseOrderClient.getPurchaseOrder(3L)).thenReturn(po3("RECEIVED"));
        when(invoiceService.createPurchaseInvoiceForPurchaseOrder(3L, "PO-3", "SUP-1001", PO_TOTAL))
                .thenThrow(openKeyTaken("PURCHASE:PO:3"));

        assertThatCode(() -> listener.onProcurementEvent(poReceived("PO-3", "SUP-1001", PO_TOTAL)))
                .doesNotThrowAnyException();
        verify(invoiceService, times(2)).hasPurchaseInvoiceForPurchaseOrder(3L);
    }

    @Test
    void businessRejectionsAreLoggedAndInfrastructureErrorsPropagate() {
        when(orderClient.getOrder(8L)).thenReturn(new OrderDto(8L, null, "CONFIRMED", TOTAL));
        when(invoiceService.createSalesInvoiceForOrder(8L, null, TOTAL))
                .thenThrow(new BadRequestException("Order 8 has no customerId; cannot invoice"));
        assertThatCode(() -> listener.onOrderEvent(orderEvent("CONFIRMED", 8, null, TOTAL)))
                .doesNotThrowAnyException();

        when(orderClient.getOrder(9L)).thenReturn(new OrderDto(9L, "customer", "CONFIRMED", TOTAL));
        when(invoiceService.createSalesInvoiceForOrder(9L, "customer", TOTAL))
                .thenThrow(new QueryTimeoutException("lock wait timeout"));
        assertThatThrownBy(() -> listener.onOrderEvent(orderEvent("CONFIRMED", 9, "customer", TOTAL)))
                .isInstanceOf(QueryTimeoutException.class);
    }
}
