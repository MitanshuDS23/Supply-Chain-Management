package com.example.shipment.events;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.common.web.ConflictException;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderClient;
import com.example.shipment.client.OrderDto;
import com.example.shipment.service.OrderGateway;
import com.example.shipment.service.ShipmentService;
import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * order-events are not authenticated (R-SEC3-events, P6): each event is checked against the order read back
 * from order-service, so a forged one (unknown order, wrong status, another customer or address) changes nothing.
 */
@ExtendWith(MockitoExtension.class)
class OrderEventListenerTest {

    private static final String ADDRESS = "221B Baker Street, London";

    @Mock
    private ShipmentService shipmentService;
    @Mock
    private OrderClient orderClient;

    private OrderEventListener listener;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        listener = new OrderEventListener(shipmentService, new OrderGateway(orderClient));
        logs = new ListAppender<>();
        logs.start();
        logger().addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        logger().detachAppender(logs);
    }

    private static Logger logger() {
        return (Logger) LoggerFactory.getLogger(OrderEventListener.class);
    }

    private static OrderEvent event(String type, long orderId, String customerId, String address) {
        return new OrderEvent(type, orderId, customerId, type, new BigDecimal("25.00"), address);
    }

    private static OrderDto order(long id, String status) {
        return new OrderDto(id, "customer", status, ADDRESS);
    }

    private static Request getOrderRequest() {
        return Request.create(Request.HttpMethod.GET, "http://order-service/orders/7", Map.of(), null,
                StandardCharsets.UTF_8, null);
    }

    private static FeignException feignError(int status, String body) {
        Response response = Response.builder().status(status).reason("status " + status).request(getOrderRequest())
                .headers(Map.of()).body(body, StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("OrderClient#getOrder(Long)", response);
    }

    private static RetryableException readTimeout() {
        return new RetryableException(-1, "Read timed out executing GET http://order-service/orders/7",
                Request.HttpMethod.GET, new SocketTimeoutException("Read timed out"), (Date) null, getOrderRequest());
    }

    private void assertLogged(Level level, String text) {
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(level);
            assertThat(e.getFormattedMessage()).contains(text);
        });
    }

    private void assertNoWarning() {
        assertThat(logs.list).noneMatch(e -> e.getLevel().isGreaterOrEqual(Level.WARN));
    }

    private void assertNothingChanged() {
        verify(shipmentService, never()).createForConfirmedOrder(any(), any(), any());
        verify(shipmentService, never()).cancelForCancelledOrder(any());
    }

    // ---------------------------------------------------------------- CONFIRMED

    @Test
    void confirmedEventCreatesTheShipmentFromTheOrderReadBack() {
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));

        listener.on(event("CONFIRMED", 7, "customer", ADDRESS));

        verify(shipmentService).createForConfirmedOrder(7L, "customer", ADDRESS);
        assertNoWarning();
    }

    @Test
    void forgedCustomerAndAddressInTheEventAreNeverUsed() {
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));

        listener.on(event("CONFIRMED", 7, "mallory", "SECTEST attacker-chosen address"));

        verify(shipmentService).createForConfirmedOrder(7L, "customer", ADDRESS);
        assertLogged(Level.WARN, "CONFIRMED event for order 7 names another customer or address than the order");
    }

    @Test
    void customerIdInAnotherCasingIsTheSameCustomer() {
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));

        listener.on(event("CONFIRMED", 7, "CUSTOMER", ADDRESS));

        verify(shipmentService).createForConfirmedOrder(7L, "customer", ADDRESS);
        assertNoWarning();
    }

    @Test
    void forgedConfirmedEventForAnUnknownOrderChangesNothing() {
        when(orderClient.getOrder(900001L)).thenThrow(feignError(404, "{\"message\":\"Order 900001 not found\"}"));

        listener.on(event("CONFIRMED", 900001, "mallory", "attacker address"));

        assertNothingChanged();
        assertLogged(Level.WARN, "CONFIRMED event for unknown order 900001 ignored");
    }

    @Test
    void forgedConfirmedEventForAnOrderThatWasNeverConfirmedChangesNothing() {
        when(orderClient.getOrder(7L)).thenReturn(order(7, "PLACED"));

        listener.on(event("CONFIRMED", 7, "customer", ADDRESS));

        assertNothingChanged();
        assertLogged(Level.WARN, "CONFIRMED event for order 7 ignored: order-service reports the order as PLACED");
    }

    /** A later state means the event was genuine, but the order no longer needs a new shipment. */
    @ParameterizedTest
    @ValueSource(strings = {"SHIPPED", "DELIVERED", "CANCELLED"})
    void confirmedEventForAnOrderThatMovedOnCreatesNoShipment(String status) {
        when(orderClient.getOrder(7L)).thenReturn(order(7, status));

        listener.on(event("CONFIRMED", 7, "customer", ADDRESS));

        assertNothingChanged();
        assertLogged(Level.INFO, "CONFIRMED event for order 7 ignored: the order is already " + status);
        assertNoWarning();
    }

    @Test
    void confirmedEventForAnOrderThatAlreadyHasAShipmentDoesNotAskOrderService() {
        when(shipmentService.hasShipmentForOrder(7L)).thenReturn(true);

        listener.on(event("CONFIRMED", 7, "customer", ADDRESS));

        assertNothingChanged();
        verifyNoInteractions(orderClient);
    }

    // ---------------------------------------------------------------- CANCELLED

    @Test
    void cancelledEventCancelsTheShipmentOnceOrderServiceConfirmsTheCancellation() {
        when(shipmentService.hasActiveShipmentForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CANCELLED"));

        listener.on(event("CANCELLED", 7, "customer", ADDRESS));

        verify(shipmentService).cancelForCancelledOrder(7L);
        assertNoWarning();
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLACED", "CONFIRMED", "SHIPPED", "DELIVERED"})
    void forgedCancelledEventForAnOrderThatIsNotCancelledChangesNothing(String status) {
        when(shipmentService.hasActiveShipmentForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L)).thenReturn(order(7, status));

        listener.on(event("CANCELLED", 7, "customer", ADDRESS));

        assertNothingChanged();
        assertLogged(Level.WARN, "CANCELLED event for order 7 ignored: order-service reports the order as " + status);
    }

    @Test
    void forgedCancelledEventForAnUnknownOrderChangesNothing() {
        when(shipmentService.hasActiveShipmentForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L)).thenThrow(feignError(404, "{\"message\":\"Order 7 not found\"}"));

        listener.on(event("CANCELLED", 7, "customer", ADDRESS));

        assertNothingChanged();
        assertLogged(Level.WARN, "CANCELLED event for unknown order 7 ignored");
    }

    @Test
    void cancelledEventWithoutAnActiveShipmentDoesNotAskOrderService() {
        listener.on(event("CANCELLED", 7, "customer", ADDRESS));

        assertNothingChanged();
        verifyNoInteractions(orderClient);
    }

    // ---------------------------------------------------------------- order-service unavailable: retried

    @Test
    void confirmedEventIsRethrownWhileOrderServiceIsUnavailableSoTheRecordIsRetried() {
        when(orderClient.getOrder(7L)).thenThrow(readTimeout());

        assertThatThrownBy(() -> listener.on(event("CONFIRMED", 7, "customer", ADDRESS)))
                .isInstanceOf(ServiceUnavailableException.class);
        assertNothingChanged();
    }

    @Test
    void cancelledEventIsRethrownWhileOrderServiceIsUnavailableSoTheRecordIsRetried() {
        when(shipmentService.hasActiveShipmentForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L))
                .thenThrow(feignError(503, "Load balancer does not contain an instance for the service order-service"));

        assertThatThrownBy(() -> listener.on(event("CANCELLED", 7, "customer", ADDRESS)))
                .isInstanceOf(ServiceUnavailableException.class);
        assertNothingChanged();
    }

    // ---------------------------------------------------------------- unchanged behaviour

    @ParameterizedTest
    @ValueSource(strings = {"CREATED", "SHIPPED", "DELIVERED", ""})
    void otherEventsNeedNeitherALookupNorAChange(String type) {
        listener.on(event(type, 7, "customer", ADDRESS));

        verifyNoInteractions(orderClient, shipmentService);
    }

    @Test
    void eventWithoutOrderIdIsIgnored() {
        listener.on(new OrderEvent("CONFIRMED", null, "customer", "CONFIRMED", null, ADDRESS));
        listener.on(null);

        verifyNoInteractions(orderClient, shipmentService);
    }

    @Test
    void concurrentCreateIsAcknowledgedNotRetried() {
        when(shipmentService.hasShipmentForOrder(7L)).thenReturn(false, true);
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));
        when(shipmentService.createForConfirmedOrder(7L, "customer", ADDRESS))
                .thenThrow(new DataIntegrityViolationException("Duplicate entry '7' for key 'uk_shipment_active_order'"));

        listener.on(event("CONFIRMED", 7, "customer", ADDRESS));

        verify(shipmentService, times(2)).hasShipmentForOrder(7L);
        assertLogged(Level.INFO, "Shipment for order 7 already exists (concurrent create)");
    }

    @Test
    void businessRejectionIsLoggedNotRetried() {
        when(shipmentService.hasActiveShipmentForOrder(7L)).thenReturn(true);
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CANCELLED"));
        when(shipmentService.cancelForCancelledOrder(7L)).thenThrow(new ConflictException("boom"));

        listener.on(event("CANCELLED", 7, "customer", ADDRESS));

        assertLogged(Level.WARN, "Order event CANCELLED for order 7 not applied: boom");
    }
}
