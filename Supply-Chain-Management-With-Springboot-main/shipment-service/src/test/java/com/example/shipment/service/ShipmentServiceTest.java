package com.example.shipment.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.example.common.events.EventPublisher;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderClient;
import com.example.shipment.client.OrderDto;
import com.example.shipment.domain.Shipment;
import com.example.shipment.domain.ShipmentStatus;
import com.example.shipment.dto.AssignShipmentRequest;
import com.example.shipment.dto.CreateShipmentRequest;
import com.example.shipment.dto.ShipmentResponse;
import com.example.shipment.dto.UpdateShipmentStatusRequest;
import com.example.shipment.events.ShipmentEvent;
import com.example.shipment.repository.ShipmentRepository;
import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ShipmentServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC);
    private static final String TOPIC = "shipment-events";
    private static final String ADDRESS = "221B Baker Street, London";

    @Mock
    private ShipmentRepository repository;
    @Mock
    private EventPublisher eventPublisher;
    @Mock
    private OrderClient orderClient;

    private ShipmentService service;
    private ListAppender<ILoggingEvent> logs;

    @BeforeEach
    void setUp() {
        service = new ShipmentService(repository, new TrackingNumberGenerator(CLOCK), eventPublisher,
                new OrderGateway(orderClient), CLOCK, TOPIC);
    }

    @AfterEach
    void tearDown() {
        TestSecurity.clear();
        if (logs != null) {
            serviceLogger().detachAppender(logs);
        }
    }

    private static Shipment shipment(long id, ShipmentStatus status, String agent, String customer) {
        Shipment s = Shipment.pending("SHP-20261116-AAAAA" + id, 100L + id, "system", "created",
                LocalDateTime.now(CLOCK));
        s.setId(id);
        s.setCustomerId(customer);
        s.setDeliveryAgentId(agent);
        s.setStatus(status);
        return s;
    }

    private static OrderDto order(long id, String status) {
        return new OrderDto(id, "customer", status, ADDRESS);
    }

    private static CreateShipmentRequest request(long orderId, String customerId, String address) {
        return new CreateShipmentRequest(orderId, customerId, "DHL", "WH-NORTH", address, null);
    }

    private static FeignException feignError(int status, String body) {
        Request request = Request.create(Request.HttpMethod.PUT, "http://order-service/orders/101/ship", Map.of(),
                null, StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(status).reason("status " + status).request(request)
                .headers(Map.of()).body(body, StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("OrderClient#shipOrder(Long,String)", response);
    }

    /** What Feign throws when the connection cannot be made: the request never reached order-service. */
    private static RetryableException unreachable() {
        return ioFailure(new SocketTimeoutException("Connect timed out"));
    }

    private static RetryableException connectionRefused() {
        return ioFailure(new ConnectException("Connection refused"));
    }

    /** What Feign throws when order-service took the request but did not answer in time: unknown outcome. */
    private static RetryableException readTimeout() {
        return ioFailure(new SocketTimeoutException("Read timed out"));
    }

    /** As FeignException.errorExecuting builds it: status -1, the I/O error as the cause. */
    private static RetryableException ioFailure(IOException cause) {
        Request request = Request.create(Request.HttpMethod.PUT, "http://order-service/orders/101/ship", Map.of(),
                null, StandardCharsets.UTF_8, null);
        return new RetryableException(-1, cause.getMessage() + " executing PUT http://order-service/orders/101/ship",
                Request.HttpMethod.PUT, cause, (Date) null, request);
    }

    /** The 503 Spring Cloud LoadBalancer answers itself when no order-service instance is registered. */
    private static FeignException noInstance() {
        return feignError(503, "Load balancer does not contain an instance for the service order-service");
    }

    private void persistAssignsId() {
        when(repository.saveAndFlush(any(Shipment.class))).thenAnswer(inv -> {
            Shipment s = inv.getArgument(0);
            s.setId(42L);
            return s;
        });
    }

    private static ch.qos.logback.classic.Logger serviceLogger() {
        return (ch.qos.logback.classic.Logger) LoggerFactory.getLogger(ShipmentService.class);
    }

    private void captureLogs() {
        logs = new ListAppender<>();
        logs.start();
        serviceLogger().addAppender(logs);
    }

    // ------------------------------------------------------------ customers' own shipments

    @Test
    void myShipmentsAreAlwaysScopedToTheCallingCustomer() {
        TestSecurity.login("customer", "CUSTOMER");
        when(repository.findOwn(eq("customer"), eq(null), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(shipment(1, ShipmentStatus.IN_TRANSIT, "delivery", "customer"))));

        var page = service.listMine(null, 0, 20);

        assertThat(page.getContent()).hasSize(1);
        assertThat(page.getContent().get(0).customerId()).isEqualTo("customer");
        verify(repository, never()).search(any(), any(), any());
    }

    // ------------------------------------------------------------ paging (CC-8)

    @Test
    void pagingIsNewestFirst() {
        TestSecurity.login("manager", "MANAGER");
        when(repository.search(isNull(), isNull(), any(Pageable.class))).thenReturn(Page.empty());

        service.list(null, 2, 20);

        ArgumentCaptor<Pageable> pageable = ArgumentCaptor.forClass(Pageable.class);
        verify(repository).search(isNull(), isNull(), pageable.capture());
        assertThat(pageable.getValue().getPageNumber()).isEqualTo(2);
        assertThat(pageable.getValue().getPageSize()).isEqualTo(20);
        assertThat(pageable.getValue().getSort())
                .isEqualTo(Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
    }

    @Test
    void pageWhoseOffsetOverflowsIs400NotA500() {
        TestSecurity.login("manager", "MANAGER");
        assertThatThrownBy(() -> service.list(null, Integer.MAX_VALUE, 2)).isInstanceOf(BadRequestException.class);
        TestSecurity.login("customer", "CUSTOMER");
        assertThatThrownBy(() -> service.listMine(null, 1_073_741_824, 2)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(repository);
    }

    @Test
    void invalidPageOrSizeIs400() {
        TestSecurity.login("customer", "CUSTOMER");
        assertThatThrownBy(() -> service.listMine(null, -1, 20)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.listMine(null, 0, 0)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.listMine(null, 0, ShipmentService.MAX_PAGE_SIZE + 1))
                .isInstanceOf(BadRequestException.class);
        verifyNoInteractions(repository);
    }

    // ------------------------------------------------------------ delivery-agent ownership

    @Test
    void deliveryAgentUpdatesOwnShipment() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "delivery", "customer");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        ShipmentResponse r = service.updateStatus(1L,
                new UpdateShipmentStatusRequest(ShipmentStatus.DISPATCHED, "WH-NORTH", null));

        assertThat(r.status()).isEqualTo(ShipmentStatus.DISPATCHED);
        assertThat(r.dispatchedAt()).isEqualTo(LocalDateTime.now(CLOCK));
        assertThat(r.trackingEvents()).last().satisfies(e -> {
            assertThat(e.recordedBy()).isEqualTo("delivery");
            assertThat(e.location()).isEqualTo("WH-NORTH");
            assertThat(e.description()).isEqualTo("Shipment dispatched");
        });
        verify(orderClient).shipOrder(101L, "delivery");
        ArgumentCaptor<ShipmentEvent> event = ArgumentCaptor.forClass(ShipmentEvent.class);
        verify(eventPublisher).publish(eq(TOPIC), eq(101L), event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("DISPATCHED");
        assertThat(event.getValue().status()).isEqualTo("DISPATCHED");
        assertThat(event.getValue().deliveryAgentId()).isEqualTo("delivery");
    }

    @Test
    void deliveryAgentCannotUpdateSomeoneElsesShipment() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "other-agent", "customer");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        assertThatThrownBy(() -> service.updateStatus(1L,
                new UpdateShipmentStatusRequest(ShipmentStatus.DISPATCHED, null, null)))
                .isInstanceOf(ForbiddenException.class);
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.ASSIGNED);
        verifyNoInteractions(orderClient);
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void deliveryAgentCannotCancelOrAssignShipmentsEvenTheirOwn() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");

        assertThatThrownBy(() -> service.cancel(2L)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.assign(2L, new AssignShipmentRequest("delivery", null)))
                .isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(repository, eventPublisher);
    }

    @Test
    void warehouseStaffMayUpdateAnyShipment() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "delivery", "customer");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        assertThat(service.updateStatus(1L, new UpdateShipmentStatusRequest(ShipmentStatus.DISPATCHED, null, null))
                .status()).isEqualTo(ShipmentStatus.DISPATCHED);
        verify(orderClient).shipOrder(101L, "delivery");
    }

    @Test
    void deliveryAgentListIsFilteredToOwnShipments() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        when(repository.search(isNull(), eq("delivery"), any(Pageable.class))).thenReturn(Page.empty());
        service.list(null, 0, 20);
        verify(repository).search(isNull(), eq("delivery"), any(Pageable.class));
    }

    @Test
    void managerListIsUnfiltered() {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = shipment(1, ShipmentStatus.PENDING, null, "customer");
        when(repository.search(eq(ShipmentStatus.PENDING), isNull(), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(s)));
        assertThat(service.list(ShipmentStatus.PENDING, 0, 20).getContent()).hasSize(1);
    }

    @Test
    void deliveryAgentCannotViewSomeoneElsesShipment() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        when(repository.findById(1L)).thenReturn(Optional.of(shipment(1, ShipmentStatus.ASSIGNED, "x", "c")));
        assertThatThrownBy(() -> service.get(1L)).isInstanceOf(ForbiddenException.class);
    }

    // ------------------------------------------------------------ tracking visibility (SEC-10)

    private Shipment trackable() {
        Shipment s = shipment(1, ShipmentStatus.DISPATCHED, "delivery", "customer");
        when(repository.findByTrackingNumber(s.getTrackingNumber())).thenReturn(Optional.of(s));
        return s;
    }

    @ParameterizedTest
    @ValueSource(strings = {"ADMIN", "SERVICE", "MANAGER", "WAREHOUSE_STAFF"})
    void dispatchersTrackEveryShipment(String role) {
        Shipment s = trackable();
        TestSecurity.login("someone", role);
        assertThat(service.track(s.getTrackingNumber()).id()).isEqualTo(1L);
    }

    @Test
    void deliveryAgentTracksOnlyShipmentsAssignedToThem() {
        Shipment s = trackable();

        TestSecurity.login("delivery", "DELIVERY_AGENT");
        assertThat(service.track(s.getTrackingNumber()).customerId()).isEqualTo("customer");

        TestSecurity.login("agent2", "DELIVERY_AGENT");
        assertThatThrownBy(() -> service.track(s.getTrackingNumber())).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void customerTracksOnlyOwnShipments() {
        Shipment s = trackable();

        TestSecurity.login("customer", "CUSTOMER");
        assertThat(service.track(s.getTrackingNumber().toLowerCase()).id()).isEqualTo(1L);

        TestSecurity.login("mallory", "CUSTOMER");
        assertThatThrownBy(() -> service.track(s.getTrackingNumber())).isInstanceOf(ForbiddenException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FINANCE", "SUPPLIER", "PROCUREMENT_OFFICER"})
    void otherRolesCannotTrackShipments(String role) {
        Shipment s = trackable();
        TestSecurity.login("customer", role); // even with the customer's username
        assertThatThrownBy(() -> service.track(s.getTrackingNumber())).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void unknownTrackingNumberIs404() {
        TestSecurity.login("customer", "CUSTOMER");
        when(repository.findByTrackingNumber("SHP-NOPE")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.track("shp-nope")).isInstanceOf(ResourceNotFoundException.class);
    }

    // ------------------------------------------------------------ identities ignore case, as in MySQL (R-ID-case)

    @Test
    void customerOpensOwnShipmentWhateverCasingItWasStoredWith() {
        Shipment s = shipment(1, ShipmentStatus.PENDING, null, "VF-CUSTOMER"); // named by staff in upper case
        when(repository.findById(1L)).thenReturn(Optional.of(s));
        when(repository.findByActiveOrderId(101L)).thenReturn(Optional.of(s));
        when(repository.findByTrackingNumber(s.getTrackingNumber())).thenReturn(Optional.of(s));

        TestSecurity.login("vf-customer", "CUSTOMER");
        assertThat(service.get(1L).id()).isEqualTo(1L);
        assertThat(service.getByOrder(101L).id()).isEqualTo(1L);
        assertThat(service.track(s.getTrackingNumber()).id()).isEqualTo(1L);

        TestSecurity.login("Vf-Customer", "CUSTOMER"); // a token whose subject was typed in another casing
        assertThat(service.get(1L).id()).isEqualTo(1L);

        TestSecurity.login("vf-customer2", "CUSTOMER");
        assertThatThrownBy(() -> service.get(1L)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void deliveryAgentOperatesShipmentAssignedInAnotherCasing() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "DELIVERY", "customer");
        when(repository.findById(1L)).thenReturn(Optional.of(s));
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        assertThat(service.get(1L).deliveryAgentId()).isEqualTo("DELIVERY");
        assertThat(service.updateStatus(1L, dispatch()).status()).isEqualTo(ShipmentStatus.DISPATCHED);
        verify(orderClient).shipOrder(101L, "DELIVERY");
    }

    @Test
    void reassigningTheSameAgentInAnotherCasingChangesNothing() {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "delivery", "customer");
        s.setCarrier("DHL");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        ShipmentResponse r = service.assign(1L, new AssignShipmentRequest("DELIVERY", null));

        assertThat(r.deliveryAgentId()).isEqualTo("delivery");
        assertThat(s.getTrackingEvents()).hasSize(1);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void carrierChangeForTheSameAgentInAnotherCasingKeepsTheStoredAgentId() {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "delivery", "customer");
        s.setCarrier("DHL");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        ShipmentResponse r = service.assign(1L, new AssignShipmentRequest("Delivery", "UPS"));

        assertThat(r.deliveryAgentId()).isEqualTo("delivery");
        assertThat(r.carrier()).isEqualTo("UPS");
        assertThat(r.trackingEvents()).last()
                .satisfies(e -> assertThat(e.description()).isEqualTo("Carrier changed to UPS"));
    }

    // ------------------------------------------------------------ SERVICE callers (P3: order-service reads shipments)

    @Test
    void serviceTokenReadsAnyShipment() {
        TestSecurity.login("order-service", "SERVICE");
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "someone", "somebody");
        when(repository.findById(1L)).thenReturn(Optional.of(s));
        when(repository.findByActiveOrderId(101L)).thenReturn(Optional.of(s));

        assertThat(service.get(1L).id()).isEqualTo(1L);
        assertThat(service.getByOrder(101L).id()).isEqualTo(1L);
    }

    // ------------------------------------------------------------ manual creation (SEC-7, DATA-3)

    @Test
    void createRejectsSecondActiveShipmentForOrderBeforeAskingOrderService() {
        TestSecurity.login("manager", "MANAGER");
        when(repository.existsByActiveOrderId(7L)).thenReturn(true);
        assertThatThrownBy(() -> service.create(request(7L, "customer", "x")))
                .isInstanceOf(ConflictException.class).hasMessageContaining("already has an active shipment");
        verifyNoInteractions(orderClient);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void createBuildsPendingShipmentWithTrackingNumberAndPublishesCreated() {
        TestSecurity.login("manager", "MANAGER");
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));
        persistAssignsId();

        ShipmentResponse r = service.create(request(7L, "customer", " " + ADDRESS + " "));

        assertThat(r.id()).isEqualTo(42L);
        assertThat(r.status()).isEqualTo(ShipmentStatus.PENDING);
        assertThat(r.trackingNumber()).matches("SHP-20261116-[A-Z0-9]{6}");
        assertThat(r.destinationAddress()).isEqualTo(ADDRESS);
        assertThat(r.carrier()).isEqualTo("DHL");
        assertThat(r.originWarehouseCode()).isEqualTo("WH-NORTH");
        assertThat(r.trackingEvents()).singleElement().satisfies(e -> assertThat(e.recordedBy()).isEqualTo("manager"));
        ArgumentCaptor<ShipmentEvent> event = ArgumentCaptor.forClass(ShipmentEvent.class);
        verify(eventPublisher).publish(eq(TOPIC), eq(7L), event.capture());
        assertThat(event.getValue().eventType()).isEqualTo("CREATED");
        assertThat(event.getValue().status()).isEqualTo("PENDING");
        assertThat(event.getValue().shipmentId()).isEqualTo(42L);
        assertThat(event.getValue().customerId()).isEqualTo("customer");
    }

    @Test
    void createTakesCustomerAndAddressFromTheOrder() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));
        persistAssignsId();

        ShipmentResponse r = service.create(request(7L, null, "  "));

        assertThat(r.customerId()).isEqualTo("customer");
        assertThat(r.destinationAddress()).isEqualTo(ADDRESS);
        assertThat(r.orderId()).isEqualTo(7L);
    }

    @Test
    void createComparesCustomerIgnoringCaseButStoresTheOrdersValue() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));
        persistAssignsId();

        ShipmentResponse r = service.create(request(7L, "CUSTOMER", ADDRESS));

        assertThat(r.customerId()).isEqualTo("customer");
    }

    @Test
    void createForAnUnknownOrderIs400() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(900001728L)).thenThrow(feignError(404, "{\"message\":\"Order 900001728 not found\"}"));

        assertThatThrownBy(() -> service.create(request(900001728L, "sectest-nobody", "attacker address")))
                .isInstanceOf(BadRequestException.class).hasMessage("Unknown order 900001728");
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(eventPublisher);
    }

    @ParameterizedTest
    @ValueSource(strings = {"PLACED", "DELIVERED", "CANCELLED"})
    void createForAnOrderThatIsNeitherConfirmedNorShippedIs409(String status) {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(7L)).thenReturn(order(7, status));

        assertThatThrownBy(() -> service.create(request(7L, null, null)))
                .isInstanceOf(ConflictException.class).hasMessageContaining("Order 7 is " + status);
        verify(repository, never()).saveAndFlush(any());
        verifyNoInteractions(eventPublisher);
    }

    /** Recovery for an order shipped while its shipment was not dispatched (R-SHIPGATE): a new shipment is allowed. */
    @Test
    void createForAShippedOrderWithoutActiveShipmentIsAllowed() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(repository.existsByActiveOrderId(7L)).thenReturn(false);
        when(orderClient.getOrder(7L)).thenReturn(order(7, "SHIPPED"));
        persistAssignsId();

        ShipmentResponse r = service.create(request(7L, null, null));

        assertThat(r.status()).isEqualTo(ShipmentStatus.PENDING);
        assertThat(r.orderId()).isEqualTo(7L);
        assertThat(r.customerId()).isEqualTo("customer");
        assertThat(r.destinationAddress()).isEqualTo(ADDRESS);
        verify(eventPublisher).publish(eq(TOPIC), eq(7L), any(ShipmentEvent.class));
    }

    @Test
    void createForAShippedOrderThatStillHasAnActiveShipmentIs409() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(repository.existsByActiveOrderId(7L)).thenReturn(true);

        assertThatThrownBy(() -> service.create(request(7L, null, null)))
                .isInstanceOf(ConflictException.class).hasMessageContaining("already has an active shipment");
        verifyNoInteractions(orderClient);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void createWithAnotherCustomerIs400() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));

        assertThatThrownBy(() -> service.create(request(7L, "sectest-nobody", null)))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("customerId");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void createWithAnotherAddressIs400() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(7L)).thenReturn(order(7, "CONFIRMED"));

        assertThatThrownBy(() -> service.create(request(7L, "customer", "SECTEST attacker-chosen address")))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("destinationAddress");
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void createWhenOrderServiceCannotAnswerIs503() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        when(orderClient.getOrder(7L)).thenThrow(feignError(503, "Load balancer does not contain an instance"));
        assertThatThrownBy(() -> service.create(request(7L, null, null)))
                .isInstanceOf(ServiceUnavailableException.class);

        when(orderClient.getOrder(8L)).thenThrow(unreachable());
        assertThatThrownBy(() -> service.create(request(8L, null, null)))
                .isInstanceOf(ServiceUnavailableException.class);
        verify(repository, never()).saveAndFlush(any());
    }

    @Test
    void deliveryAgentCannotCreateShipments() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        assertThatThrownBy(() -> service.create(request(7L, null, null))).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(orderClient, repository, eventPublisher);
    }

    // ------------------------------------------------------------ dispatch gate (DATA-3)

    private Shipment assigned() {
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "delivery", "customer");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));
        return s;
    }

    private static UpdateShipmentStatusRequest dispatch() {
        return new UpdateShipmentStatusRequest(ShipmentStatus.DISPATCHED, "WH-NORTH", null);
    }

    private void assertUnchanged(Shipment s) {
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.ASSIGNED);
        assertThat(s.getDispatchedAt()).isNull();
        assertThat(s.getTrackingEvents()).hasSize(1);
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void dispatchShipsTheOrderFirstAndCommitsAfterA2xx() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();

        ShipmentResponse r = service.updateStatus(1L, dispatch());

        assertThat(r.status()).isEqualTo(ShipmentStatus.DISPATCHED);
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.DISPATCHED);
        InOrder order = inOrder(orderClient, eventPublisher);
        order.verify(orderClient).shipOrder(101L, "delivery");
        order.verify(eventPublisher).publish(eq(TOPIC), eq(101L), any(ShipmentEvent.class));
    }

    @Test
    void dispatchRefusedByOrderServiceIs409AndLeavesTheShipmentUnchanged() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(feignError(409, "{\"status\":409,\"message\":\"Order 101 is CANCELLED and cannot be shipped\"}"))
                .when(orderClient).shipOrder(101L, "delivery");

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 101 is CANCELLED; the shipment cannot be dispatched");
        assertUnchanged(s);
    }

    @Test
    void dispatchForAnOrderUnknownToOrderServiceIs409() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        Shipment s = assigned();
        doThrow(feignError(404, "{\"message\":\"Order 101 not found\"}"))
                .when(orderClient).shipOrder(101L, "delivery");

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 101 is unknown; the shipment cannot be dispatched");
        assertUnchanged(s);
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 401, 403})
    void dispatchRejectedByOrderServiceWithAnother4xxIs503AndDoesNotReadTheOrder(int status) {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(feignError(status, "{\"message\":\"boom\"}")).when(orderClient).shipOrder(101L, "delivery");

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("order-service rejected the ship request (status " + status
                        + "); the shipment was not dispatched");
        assertUnchanged(s);
        verify(orderClient, never()).getOrder(any());
    }

    static List<FeignException> requestsThatNeverReachedOrderService() {
        return List.of(unreachable(), connectionRefused(), noInstance());
    }

    @ParameterizedTest
    @MethodSource("requestsThatNeverReachedOrderService")
    void dispatchThatNeverReachedOrderServiceIs503AndDoesNotReadTheOrder(FeignException failure) {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(failure).when(orderClient).shipOrder(101L, "delivery");

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("order-service is unavailable; the shipment was not dispatched. Please retry");
        assertUnchanged(s);
        verify(orderClient, never()).getOrder(any());
    }

    // ---- unknown outcome (R-SHIPGATE): the order may have been shipped after shipment-service gave up

    static List<FeignException> requestsWithAnUnknownOutcome() {
        return List.of(readTimeout(), feignError(500, "{\"message\":\"boom\"}"), feignError(502, "Bad Gateway"),
                feignError(503, "{\"message\":\"order-service is restarting\"}"), feignError(504, "Gateway Timeout"));
    }

    @ParameterizedTest
    @MethodSource("requestsWithAnUnknownOutcome")
    void dispatchWithAnUnknownOutcomeCommitsWhenTheOrderReadsBackShipped(FeignException failure) {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(failure).when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenReturn(order(101, "SHIPPED"));

        ShipmentResponse r = service.updateStatus(1L, dispatch());

        assertThat(r.status()).isEqualTo(ShipmentStatus.DISPATCHED);
        assertThat(s.getDispatchedAt()).isEqualTo(LocalDateTime.now(CLOCK));
        InOrder order = inOrder(orderClient, eventPublisher);
        order.verify(orderClient).shipOrder(101L, "delivery");
        order.verify(orderClient).getOrder(101L);
        order.verify(eventPublisher).publish(eq(TOPIC), eq(101L), any(ShipmentEvent.class));
    }

    @Test
    void dispatchWithAnUnknownOutcomeCommitsWhenTheOrderIsAlreadyDelivered() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        Shipment s = assigned();
        doThrow(readTimeout()).when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenReturn(order(101, "DELIVERED"));

        assertThat(service.updateStatus(1L, dispatch()).status()).isEqualTo(ShipmentStatus.DISPATCHED);
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.DISPATCHED);
    }

    @Test
    void dispatchWithAnUnknownOutcomeIs503WhileTheOrderIsStillConfirmed() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(readTimeout()).when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenReturn(order(101, "CONFIRMED"));

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Dispatch outcome unknown: order-service did not confirm the ship request and order 101"
                        + " is still CONFIRMED; the shipment was not dispatched. Please retry");
        assertUnchanged(s);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED", "PLACED"})
    void dispatchWithAnUnknownOutcomeIs409WhenTheOrderCannotBeShipped(String status) {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(feignError(500, "{\"message\":\"boom\"}")).when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenReturn(order(101, status));

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 101 is " + status + "; the shipment cannot be dispatched");
        assertUnchanged(s);
    }

    @Test
    void dispatchWithAnUnknownOutcomeIs409WhenTheOrderNoLongerExists() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(readTimeout()).when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenThrow(feignError(404, "{\"message\":\"Order 101 not found\"}"));

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 101 is unknown; the shipment cannot be dispatched");
        assertUnchanged(s);
    }

    static List<RuntimeException> failedReadBacks() {
        return List.of(readTimeout(), unreachable(), feignError(500, "{\"message\":\"boom\"}"));
    }

    @ParameterizedTest
    @MethodSource("failedReadBacks")
    void dispatchWithAnUnknownOutcomeAndAnUnreadableOrderIs503SayingTheOrderMayBeShipped(RuntimeException readBack) {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(readTimeout()).when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenThrow(readBack);

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch()))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Dispatch outcome unknown: order 101 may already be SHIPPED, but order-service could not"
                        + " confirm it; the shipment was not dispatched. Retry the dispatch");
        assertUnchanged(s);
        verify(orderClient).getOrder(101L); // read back once, never retried in a loop
    }

    @Test
    void retriedDispatchAfterAnUnknownOutcomeConverges() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = assigned();
        doThrow(readTimeout()).doNothing().when(orderClient).shipOrder(101L, "delivery");
        when(orderClient.getOrder(101L)).thenReturn(order(101, "CONFIRMED"));

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch())).isInstanceOf(ServiceUnavailableException.class);
        assertThat(service.updateStatus(1L, dispatch()).status()).isEqualTo(ShipmentStatus.DISPATCHED);
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.DISPATCHED);
    }

    @Test
    void readFailuresAreClassifiedByWhetherTheRequestCouldHaveArrived() {
        assertThat(OrderGateway.neverSent(unreachable())).isTrue();
        assertThat(OrderGateway.neverSent(connectionRefused())).isTrue();
        assertThat(OrderGateway.neverSent(noInstance())).isTrue();
        assertThat(OrderGateway.neverSent(ioFailure(new java.net.UnknownHostException("order-service")))).isTrue();
        assertThat(OrderGateway.neverSent(readTimeout())).isFalse();
        assertThat(OrderGateway.neverSent(ioFailure(new java.net.SocketException("Connection reset")))).isFalse();
        assertThat(OrderGateway.neverSent(feignError(503, "{\"message\":\"down\"}"))).isFalse();
        assertThat(OrderGateway.neverSent(feignError(500, ""))).isFalse();
        assertThat(OrderGateway.neverSent(new IllegalStateException("unexpected"))).isFalse();
    }

    @Test
    void invalidDispatchNeverReachesOrderService() {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        Shipment s = shipment(1, ShipmentStatus.PENDING, null, "customer");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        assertThatThrownBy(() -> service.updateStatus(1L, dispatch())).isInstanceOf(ConflictException.class);
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.PENDING);
        verifyNoInteractions(orderClient, eventPublisher);
    }

    @Test
    void laterStatusChangesDoNotCallOrderService() {
        TestSecurity.login("delivery", "DELIVERY_AGENT");
        Shipment s = shipment(1, ShipmentStatus.DISPATCHED, "delivery", "customer");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        assertThat(service.updateStatus(1L, new UpdateShipmentStatusRequest(ShipmentStatus.IN_TRANSIT, null, null))
                .status()).isEqualTo(ShipmentStatus.IN_TRANSIT);
        verifyNoInteractions(orderClient);
    }

    @Test
    void orderStateIsReadFromOrderServicesMessage() {
        assertThat(OrderGateway.orderState("Order 5 is PLACED and cannot be shipped")).isEqualTo("PLACED");
        assertThat(OrderGateway.orderState("Order 5 cannot change from CANCELLED to SHIPPED")).isEqualTo("CANCELLED");
        assertThat(OrderGateway.orderState("The resource is being modified by another request; please retry"))
                .isEqualTo("not shippable (The resource is being modified by another request; please retry)");
        assertThat(OrderGateway.orderState(null)).isEqualTo("not shippable");
    }

    // ------------------------------------------------------------ order events

    @Test
    void confirmedOrderEventIsIdempotent() {
        when(repository.existsByOrderId(7L)).thenReturn(true);
        assertThat(service.createForConfirmedOrder(7L, "customer", "addr")).isEmpty();
        verify(repository, never()).saveAndFlush(any());
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void confirmedOrderEventCreatesPendingShipment() {
        when(repository.existsByOrderId(7L)).thenReturn(false);
        persistAssignsId();
        ShipmentResponse r = service.createForConfirmedOrder(7L, "customer", "1 Main St").orElseThrow();
        assertThat(r.customerId()).isEqualTo("customer");
        assertThat(r.destinationAddress()).isEqualTo("1 Main St");
        assertThat(r.status()).isEqualTo(ShipmentStatus.PENDING);
        assertThat(r.trackingEvents()).singleElement().satisfies(e -> assertThat(e.recordedBy()).isEqualTo("system"));
        verifyNoInteractions(orderClient);
    }

    @Test
    void cancelledOrderCancelsUndispatchedShipment() {
        Shipment s = shipment(1, ShipmentStatus.ASSIGNED, "delivery", "customer");
        when(repository.findActiveByOrderIdForUpdate(101L)).thenReturn(Optional.of(s));
        assertThat(service.cancelForCancelledOrder(101L)).isPresent();
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.CANCELLED);
        assertThat(s.getActiveOrderId()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = ShipmentStatus.class, names = {"DISPATCHED", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED",
            "FAILED"})
    void cancelledOrderLeavesDispatchedShipmentAloneAndLogsAnError(ShipmentStatus status) {
        captureLogs();
        Shipment s = shipment(1, status, "delivery", "customer");
        when(repository.findActiveByOrderIdForUpdate(101L)).thenReturn(Optional.of(s));

        assertThat(service.cancelForCancelledOrder(101L)).isEmpty();

        assertThat(s.getStatus()).isEqualTo(status);
        verify(eventPublisher, never()).publish(anyString(), any(), any());
        assertThat(logs.list).anySatisfy(e -> {
            assertThat(e.getLevel()).isEqualTo(Level.ERROR);
            assertThat(e.getFormattedMessage()).contains("Order 101 was cancelled").contains(status.name())
                    .contains(s.getTrackingNumber());
        });
    }

    // ------------------------------------------------------------ cancellation & assignment

    @Test
    void cancelAfterDispatchIsConflict() {
        TestSecurity.login("manager", "MANAGER");
        when(repository.findByIdForUpdate(1L))
                .thenReturn(Optional.of(shipment(1, ShipmentStatus.DISPATCHED, "delivery", "c")));
        assertThatThrownBy(() -> service.cancel(1L)).isInstanceOf(ConflictException.class);
        verifyNoInteractions(orderClient);
    }

    @ParameterizedTest
    @ValueSource(strings = {"CONFIRMED", "CANCELLED"})
    void warehouseStaffCancelsPendingShipmentOfAnOrderThatIsNotShipped(String orderStatus) {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        Shipment s = shipment(1, ShipmentStatus.PENDING, null, "c");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));
        when(orderClient.getOrder(101L)).thenReturn(order(101, orderStatus));

        assertThat(service.cancel(1L).status()).isEqualTo(ShipmentStatus.CANCELLED);
        assertThat(s.getActiveOrderId()).isNull();
        verify(orderClient).getOrder(101L);
        verify(eventPublisher).publish(eq(TOPIC), eq(101L), any(ShipmentEvent.class));
    }

    /** DISPATCHED -> FAILED -> ASSIGNED is a cancellable status again, but the order was shipped by that dispatch. */
    @Test
    void cancelOfAShipmentThatWasDispatchedBeforeIs409WithoutAskingOrderService() {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = Shipment.pending("SHP-20261116-AAAAA1", 101L, "system", "created", LocalDateTime.now(CLOCK));
        s.setId(1L);
        s.setDeliveryAgentId("delivery");
        LocalDateTime t = LocalDateTime.now(CLOCK);
        s.transitionTo(ShipmentStatus.ASSIGNED, null, null, "manager", t);
        s.transitionTo(ShipmentStatus.DISPATCHED, null, null, "delivery", t.plusMinutes(1));
        s.transitionTo(ShipmentStatus.FAILED, null, "nobody home", "delivery", t.plusMinutes(2));
        s.transitionTo(ShipmentStatus.ASSIGNED, null, "retry", "manager", t.plusMinutes(3));
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));

        assertThatThrownBy(() -> service.cancel(1L))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Shipment SHP-20261116-AAAAA1 was dispatched before and can no longer be cancelled;"
                        + " dispatch it again instead");
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.ASSIGNED);
        assertThat(s.getActiveOrderId()).isEqualTo(101L);
        verifyNoInteractions(orderClient, eventPublisher);
    }

    @ParameterizedTest
    @ValueSource(strings = {"SHIPPED", "DELIVERED"})
    void cancelIsRefusedWhileTheOrderIsShippedOrDelivered(String orderStatus) {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = assigned();
        when(orderClient.getOrder(101L)).thenReturn(order(101, orderStatus));

        assertThatThrownBy(() -> service.cancel(1L))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 101 is " + orderStatus + "; dispatch this shipment instead of cancelling it");
        assertUnchanged(s);
        assertThat(s.getActiveOrderId()).isEqualTo(101L);
    }

    static List<RuntimeException> orderServiceFailures() {
        return List.of(unreachable(), readTimeout(), noInstance(), feignError(500, "{\"message\":\"boom\"}"),
                feignError(403, "{\"message\":\"Forbidden\"}"));
    }

    @ParameterizedTest
    @MethodSource("orderServiceFailures")
    void cancelWhenOrderServiceCannotAnswerIs503AndLeavesTheShipmentUnchanged(RuntimeException failure) {
        TestSecurity.login("warehouse", "WAREHOUSE_STAFF");
        Shipment s = assigned();
        when(orderClient.getOrder(101L)).thenThrow(failure);

        assertThatThrownBy(() -> service.cancel(1L))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("order-service is unavailable; could not check order 101, so shipment"
                        + " SHP-20261116-AAAAA1 was not cancelled. Please retry");
        assertUnchanged(s);
    }

    @Test
    void cancelOfAShipmentWhoseOrderNoLongerExistsIsAllowed() {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = assigned();
        when(orderClient.getOrder(101L)).thenThrow(feignError(404, "{\"message\":\"Order 101 not found\"}"));

        assertThat(service.cancel(1L).status()).isEqualTo(ShipmentStatus.CANCELLED);
        assertThat(s.getActiveOrderId()).isNull();
    }

    @Test
    void failedShipmentCanBeReassigned() {
        TestSecurity.login("manager", "MANAGER");
        Shipment s = shipment(1, ShipmentStatus.FAILED, "delivery", "c");
        when(repository.findByIdForUpdate(1L)).thenReturn(Optional.of(s));
        ShipmentResponse r = service.assign(1L, new AssignShipmentRequest("delivery2", "UPS"));
        assertThat(r.status()).isEqualTo(ShipmentStatus.ASSIGNED);
        assertThat(r.deliveryAgentId()).isEqualTo("delivery2");
        assertThat(r.carrier()).isEqualTo("UPS");
    }

    @Test
    void deliveredShipmentCannotBeAssigned() {
        TestSecurity.login("manager", "MANAGER");
        when(repository.findByIdForUpdate(1L))
                .thenReturn(Optional.of(shipment(1, ShipmentStatus.DELIVERED, "delivery", "c")));
        assertThatThrownBy(() -> service.assign(1L, new AssignShipmentRequest("delivery2", null)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void missingShipmentIs404() {
        TestSecurity.login("manager", "MANAGER");
        when(repository.findByIdForUpdate(9L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.cancel(9L)).isInstanceOf(ResourceNotFoundException.class);
    }
}
