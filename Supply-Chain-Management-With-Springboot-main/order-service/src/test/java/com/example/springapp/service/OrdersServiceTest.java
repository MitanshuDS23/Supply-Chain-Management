package com.example.springapp.service;

import com.example.common.events.EventPublisher;
import com.example.common.security.AuthUser;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProductClient;
import com.example.springapp.client.ProductDTO;
import com.example.springapp.client.StockChangeRequest;
import com.example.springapp.client.UserAccount;
import com.example.springapp.client.UserClient;
import com.example.springapp.client.VoidOperationRequest;
import com.example.springapp.dto.CreateOrderRequest;
import com.example.springapp.dto.OrderItemRequest;
import com.example.springapp.dto.OrderResponse;
import com.example.springapp.events.OrderEvent;
import com.example.springapp.events.OrderEvent.OrderEventType;
import com.example.springapp.events.ShipmentEvent;
import com.example.springapp.models.OrderItem;
import com.example.springapp.models.OrderStatus;
import com.example.springapp.models.Orders;
import com.example.springapp.repositories.OrdersRepo;
import feign.FeignException;
import feign.Request;
import feign.Response;
import feign.RetryableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionSystemException;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OrdersServiceTest {

    private static final String TOPIC = "order-events";
    private static final String UUID_RE = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

    @Mock
    OrdersRepo ordersRepo;
    @Mock
    ProductClient productClient;
    @Mock
    InventoryClient inventoryClient;
    @Mock
    UserClient userClient;
    @Mock
    EventPublisher eventPublisher;
    @Mock
    PlatformTransactionManager txManager;

    OrdersService service;

    @BeforeEach
    void setUp() {
        service = new OrdersService(ordersRepo, productClient, new StockReservationService(inventoryClient),
                new CustomerVerifier(userClient), eventPublisher, txManager, TOPIC);
    }

    @AfterEach
    void clearSecurity() {
        SecurityContextHolder.clearContext();
    }

    // ------------------------------------------------------------------ placement & compensation

    @Nested
    class PlaceOrder {

        @BeforeEach
        void customer() {
            login("alice", "CUSTOMER");
        }

        @Test
        void reservationFailureVoidsEveryLineInReverseAndPersistsNothing() {
            stubProducts(1L, 2L, 3L);
            lenient().doThrow(feignError(409,
                            "{\"message\":\"Insufficient stock for product 2: requested 5, available 1\"}"))
                    .when(inventoryClient).reduceStock(eq(2L), any());

            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 2), line(2L, 5), line(3L, 1))))
                    .isInstanceOf(ConflictException.class)
                    .hasMessageContaining("Insufficient stock for product 2");

            String key = attemptKey("rsv");
            assertThat(inventoryCalls()).containsExactly(
                    "reduce 1 " + key + "-0", "reduce 2 " + key + "-1",
                    "void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
            verify(ordersRepo, never()).save(any());
            verifyNoInteractions(eventPublisher, txManager);
        }

        @Test
        void reservationTimeoutWithUnknownOutcomeVoidsEveryLine() {
            stubProducts(1L, 2L, 3L);
            lenient().doThrow(readTimeout()).when(inventoryClient).reduceStock(eq(2L), any());

            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 2), line(2L, 5), line(3L, 1))))
                    .isInstanceOf(ServiceUnavailableException.class)
                    .hasMessage("Cannot reserve stock for product 2: inventory-service is unavailable");

            // the timed-out line may have been applied: it is voided like every other line of the attempt
            String key = attemptKey("rsv");
            assertThat(inventoryCalls()).containsExactly(
                    "reduce 1 " + key + "-0", "reduce 2 " + key + "-1",
                    "void 3 " + key + "-2", "void 2 " + key + "-1", "void 1 " + key + "-0");
            verify(ordersRepo, never()).save(any());
        }

        @Test
        void productWithoutInventoryRecordIs409AndTheAttemptIsVoided() {
            stubProducts(1L, 2L);
            lenient().doThrow(feignError(404, "{\"message\":\"Inventory not found\"}"))
                    .when(inventoryClient).reduceStock(eq(2L), any());

            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 1), line(2L, 1))))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Product 2 has no inventory record");

            String key = attemptKey("rsv");
            assertThat(inventoryCalls()).containsExactly("reduce 1 " + key + "-0", "reduce 2 " + key + "-1",
                    "void 2 " + key + "-1", "void 1 " + key + "-0");
            verify(ordersRepo, never()).save(any());
        }

        @Test
        void inventoryDownFailsWith503AfterVoidingTheAttempt() {
            stubProducts(1L, 2L);
            lenient().doThrow(feignError(503, "Load balancer does not contain an instance"))
                    .when(inventoryClient).reduceStock(eq(2L), any());

            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 4), line(2L, 1))))
                    .isInstanceOf(ServiceUnavailableException.class);

            String key = attemptKey("rsv");
            assertThat(inventoryCalls()).containsExactly("reduce 1 " + key + "-0", "reduce 2 " + key + "-1",
                    "void 2 " + key + "-1", "void 1 " + key + "-0");
            verify(inventoryClient, never()).releaseStock(anyLong(), any());
            verify(ordersRepo, never()).save(any());
        }

        @Test
        void unknownProductIs400BeforeAnyReservation() {
            when(productClient.getProductById(9L)).thenThrow(feignError(404, "{\"message\":\"Product not found\"}"));

            assertThatThrownBy(() -> service.placeOrder(request(line(9L, 1))))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Unknown product: 9");

            verifyNoInteractions(inventoryClient);
            verify(ordersRepo, never()).save(any());
        }

        @Test
        void productServiceAnsweringWithoutABodyIsAnUnknownProduct() {
            when(productClient.getProductById(9L)).thenReturn(null);

            assertThatThrownBy(() -> service.placeOrder(request(line(9L, 1))))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Unknown product: 9");
            verifyNoInteractions(inventoryClient);
        }

        @Test
        void commitFailureVoidsTheWholeReservation() {
            stubProducts(1L, 2L);
            stubSave();
            doThrow(new TransactionSystemException("commit failed")).when(txManager).commit(any());

            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 2), line(2L, 3))))
                    .isInstanceOf(TransactionSystemException.class);

            String key = attemptKey("rsv");
            assertThat(inventoryCalls()).containsExactly("reduce 1 " + key + "-0", "reduce 2 " + key + "-1",
                    "void 2 " + key + "-1", "void 1 " + key + "-0");
            verify(inventoryClient, never()).releaseStock(anyLong(), any());
        }

        @Test
        void mergesDuplicatesAndPricesFromProductService() {
            when(productClient.getProductById(1L)).thenReturn(new ProductDTO(1L, "Milk", new BigDecimal("2.50")));
            when(productClient.getProductById(2L)).thenReturn(new ProductDTO(2L, "Bread", new BigDecimal("10")));
            stubSave();

            OrderResponse order = service.placeOrder(request(line(1L, 2), line(2L, 1), line(1L, 3)));

            verify(inventoryClient).reduceStock(eq(1L), qty(5));
            verify(inventoryClient).reduceStock(eq(2L), qty(1));
            verify(inventoryClient, never()).voidOperation(any());
            verify(productClient, times(1)).getProductById(1L);
            assertThat(order.status()).isEqualTo(OrderStatus.PLACED);
            assertThat(order.customerid()).isEqualTo("alice");
            assertThat(order.items()).hasSize(2);
            assertThat(order.items().get(0).unitPrice()).isEqualByComparingTo("2.50");
            assertThat(order.items().get(0).totalPrice()).isEqualByComparingTo("12.50");
            assertThat(order.items().get(0).orderId()).isEqualTo(42L);
            assertThat(order.totalAmount()).isEqualByComparingTo("22.50");

            OrderEvent event = publishedEvent();
            assertThat(event.eventType()).isEqualTo(OrderEventType.CREATED);
            assertThat(event.customerId()).isEqualTo("alice");
            assertThat(event.items()).extracting(OrderEvent.Item::productId).containsExactly(1L, 2L);
            assertThat(event.items()).extracting(OrderEvent.Item::quantity).containsExactly(5, 1);
        }

        @Test
        void stockLedgerNamesTheServiceNeverTheCustomer() {
            stubProducts(1L, 2L);
            stubSave();
            service.placeOrder(request(line(1L, 1), line(2L, 1)));

            ArgumentCaptor<StockChangeRequest> captor = ArgumentCaptor.forClass(StockChangeRequest.class);
            verify(inventoryClient, times(2)).reduceStock(anyLong(), captor.capture());
            assertThat(captor.getAllValues()).allSatisfy(r -> {
                assertThat(r.performedBy()).isEqualTo("order-service");
                assertThat(r.notes()).isEqualTo("Reserved for a new order");
            });
            assertThat(captor.getAllValues()).extracting(StockChangeRequest::operationId)
                    .allMatch(id -> id.matches("rsv-" + UUID_RE + "-[01]"))
                    .doesNotHaveDuplicates();
        }

        @Test
        void eachPlacementAttemptUsesAFreshKey() {
            stubProducts(1L);
            stubSave();
            service.placeOrder(request(line(1L, 1)));
            service.placeOrder(request(line(1L, 1)));

            ArgumentCaptor<StockChangeRequest> captor = ArgumentCaptor.forClass(StockChangeRequest.class);
            verify(inventoryClient, times(2)).reduceStock(eq(1L), captor.capture());
            assertThat(captor.getAllValues()).extracting(StockChangeRequest::operationId).doesNotHaveDuplicates();
        }

        @Test
        void customerCannotOrderForSomeoneElseAndNoAccountLookupIsMade() {
            stubProducts(1L);
            stubSave();
            CreateOrderRequest req = request(line(1L, 1));
            req.setCustomerid("bob");

            assertThat(service.placeOrder(req).customerid()).isEqualTo("alice");
            verifyNoInteractions(userClient);
        }

        @Test
        void productWithoutPriceCannotBeOrdered() {
            when(productClient.getProductById(1L)).thenReturn(new ProductDTO(1L, "Free", null));
            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 1)))).isInstanceOf(ConflictException.class);
            verifyNoInteractions(inventoryClient);
        }
    }

    // ------------------------------------------------------------------ staff ordering for a customer

    @Nested
    class StaffOrdersForACustomer {

        @BeforeEach
        void manager() {
            login("manager", "MANAGER");
        }

        @Test
        void managerMayOrderForAnActiveCustomer() {
            when(userClient.getUser("bob")).thenReturn(account("bob", "CUSTOMER", true));
            stubProducts(1L);
            stubSave();

            assertThat(service.placeOrder(forCustomer("bob")).customerid()).isEqualTo("bob");
        }

        @Test
        void theUsernameStoredByUserServiceIsUsed() {
            when(userClient.getUser("Bob")).thenReturn(account("bob", "CUSTOMER", true));
            stubProducts(1L);
            stubSave();

            assertThat(service.placeOrder(forCustomer("Bob")).customerid()).isEqualTo("bob");
        }

        @Test
        void unknownCustomerIs400AndNothingIsReserved() {
            when(userClient.getUser("walk-in-607")).thenThrow(feignError(404, "{\"message\":\"User not found\"}"));

            assertThatThrownBy(() -> service.placeOrder(forCustomer("walk-in-607")))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Unknown customer walk-in-607");
            verifyNoInteractions(productClient, inventoryClient, txManager);
        }

        @Test
        void nonCustomerAccountIs400() {
            when(userClient.getUser("warehouse")).thenReturn(account("warehouse", "WAREHOUSE_STAFF", true));

            assertThatThrownBy(() -> service.placeOrder(forCustomer("warehouse")))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("not a CUSTOMER account");
            verifyNoInteractions(productClient, inventoryClient);
        }

        @Test
        void inactiveCustomerIs400() {
            when(userClient.getUser("bob")).thenReturn(account("bob", "CUSTOMER", false));

            assertThatThrownBy(() -> service.placeOrder(forCustomer("bob")))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessageContaining("inactive");
            verifyNoInteractions(productClient, inventoryClient);
        }

        @Test
        void userServiceUnavailableIs503() {
            when(userClient.getUser("bob")).thenThrow(readTimeout());

            assertThatThrownBy(() -> service.placeOrder(forCustomer("bob")))
                    .isInstanceOf(ServiceUnavailableException.class)
                    .hasMessage("Cannot verify customer bob: user-service is unavailable");
            verifyNoInteractions(productClient, inventoryClient);
        }

        @Test
        void staffNamingThemselvesNeedsNoLookup() {
            stubProducts(1L);
            stubSave();

            assertThat(service.placeOrder(forCustomer("manager")).customerid()).isEqualTo("manager");
            verifyNoInteractions(userClient);
        }

        @Test
        void serviceCallerIsCheckedToo() {
            login("billing-service", "SERVICE");
            when(userClient.getUser("ghost")).thenThrow(feignError(404, ""));

            assertThatThrownBy(() -> service.placeOrder(forCustomer("ghost")))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("Unknown customer ghost");
        }

        @Test
        void serviceCallerMustNameTheCustomer() {
            login("billing-service", "SERVICE");

            assertThatThrownBy(() -> service.placeOrder(request(line(1L, 1))))
                    .isInstanceOf(BadRequestException.class)
                    .hasMessage("customerid is required when a service places an order");
            verifyNoInteractions(userClient);
        }

        private CreateOrderRequest forCustomer(String customerId) {
            CreateOrderRequest req = request(line(1L, 1));
            req.setCustomerid(customerId);
            return req;
        }
    }

    // ------------------------------------------------------------------ transitions

    @Test
    void acceptMovesPlacedToConfirmedAndPublishes() {
        login("warehouse", "WAREHOUSE_STAFF");
        Orders order = existing(1L, "alice", OrderStatus.PLACED);

        assertThat(service.acceptOrder(1L).status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(publishedEvent().eventType()).isEqualTo(OrderEventType.CONFIRMED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.CONFIRMED);
    }

    @Test
    void invalidTransitionsAreRejectedWith409() {
        login("manager", "MANAGER");
        existing(1L, "alice", OrderStatus.SHIPPED);
        existing(2L, "alice", OrderStatus.PLACED);
        existing(3L, "alice", OrderStatus.CONFIRMED);

        assertThatThrownBy(() -> service.acceptOrder(1L)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.transferOrder(2L, "delivery")).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> service.deliverOrder(3L)).isInstanceOf(ConflictException.class);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void transferSetsDeliveryAgentAndDeliverCompletes() {
        login("manager", "MANAGER");
        Orders order = existing(1L, "alice", OrderStatus.CONFIRMED);

        assertThat(service.transferOrder(1L, " delivery ").deliveryboyid()).isEqualTo("delivery");
        assertThat(service.deliverOrder(1L).status()).isEqualTo(OrderStatus.DELIVERED);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
    }

    @Test
    void deliveryAgentCanOnlyDeliverOwnAssignment() {
        Orders order = existing(1L, "alice", OrderStatus.SHIPPED);
        order.setDeliveryboyid("someone-else");
        login("delivery", "DELIVERY_AGENT");

        assertThatThrownBy(() -> service.deliverOrder(1L)).isInstanceOf(ForbiddenException.class);

        order.setDeliveryboyid("delivery");
        assertThat(service.deliverOrder(1L).status()).isEqualTo(OrderStatus.DELIVERED);
    }

    @Test
    void unknownOrderIs404() {
        login("manager", "MANAGER");
        when(ordersRepo.findByIdForUpdate(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.acceptOrder(99L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void pageOffsetOverflowIs400NotA500() {
        login("manager", "MANAGER");

        assertThatThrownBy(() -> service.getOrders(Integer.MAX_VALUE, 2)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.getOrders(0, 501)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(ordersRepo);
    }

    // ------------------------------------------------------------------ ship gate (internal)

    @Nested
    class ShipGate {

        @BeforeEach
        void serviceCaller() {
            login("shipment-service", "SERVICE");
        }

        @Test
        void confirmedOrderMovesToShippedAndPublishes() {
            Orders order = existing(1L, "alice", OrderStatus.CONFIRMED);

            assertThat(service.shipOrder(1L, null).status()).isEqualTo(OrderStatus.SHIPPED);

            assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
            OrderEvent event = publishedEvent();
            assertThat(event.eventType()).isEqualTo(OrderEventType.SHIPPED);
            assertThat(event.status()).isEqualTo(OrderStatus.SHIPPED);
            verifyNoInteractions(inventoryClient);
        }

        @Test
        void optionalDeliveryAgentIsRecordedLikeTheDispatchedEventDid() {
            Orders order = existing(1L, "alice", OrderStatus.CONFIRMED);

            assertThat(service.shipOrder(1L, " delivery ").deliveryboyid()).isEqualTo("delivery");
            assertThat(order.getDeliveryboyid()).isEqualTo("delivery");
        }

        @Test
        void shippedOrDeliveredOrderIsIdempotent() {
            Orders shipped = existing(1L, "alice", OrderStatus.SHIPPED);
            Orders delivered = existing(2L, "alice", OrderStatus.DELIVERED);

            assertThat(service.shipOrder(1L, null).status()).isEqualTo(OrderStatus.SHIPPED);
            assertThat(service.shipOrder(1L, "delivery").status()).isEqualTo(OrderStatus.SHIPPED);
            assertThat(service.shipOrder(2L, null).status()).isEqualTo(OrderStatus.DELIVERED);

            assertThat(shipped.getStatus()).isEqualTo(OrderStatus.SHIPPED);
            assertThat(shipped.getDeliveryboyid()).isNull();
            assertThat(delivered.getStatus()).isEqualTo(OrderStatus.DELIVERED);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void placedOrCancelledOrderCannotBeShipped() {
            Orders placed = existing(1L, "alice", OrderStatus.PLACED);
            Orders cancelled = existing(2L, "alice", OrderStatus.CANCELLED);

            assertThatThrownBy(() -> service.shipOrder(1L, null))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Order 1 is PLACED and cannot be shipped");
            assertThatThrownBy(() -> service.shipOrder(2L, null))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Order 2 is CANCELLED and cannot be shipped");

            assertThat(placed.getStatus()).isEqualTo(OrderStatus.PLACED);
            assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
            verifyNoInteractions(eventPublisher);
        }

        @Test
        void unknownOrderIs404() {
            when(ordersRepo.findByIdForUpdate(99L)).thenReturn(Optional.empty());
            assertThatThrownBy(() -> service.shipOrder(99L, null)).isInstanceOf(ResourceNotFoundException.class);
        }

        @Test
        void tooLongDeliveryAgentIs400() {
            assertThatThrownBy(() -> service.shipOrder(1L, "x".repeat(101))).isInstanceOf(BadRequestException.class);
            verifyNoInteractions(ordersRepo);
        }

        @Test
        void dispatchedEventAfterTheShipGateIsANoOp() {
            Orders order = existing(1L, "alice", OrderStatus.CONFIRMED);
            service.shipOrder(1L, null);

            service.applyShipmentEvent(shipment("DISPATCHED", 1L, "delivery"));

            assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
            assertThat(order.getDeliveryboyid()).isNull();
            verify(eventPublisher, times(1)).publish(eq(TOPIC), eq(1L), any());
        }

        @Test
        void shippedOrderCannotBeCancelled() {
            existing(1L, "alice", OrderStatus.SHIPPED, item(10L, 2));
            login("manager", "MANAGER");
            assertThatThrownBy(() -> service.cancelOrder(1L))
                    .isInstanceOf(ConflictException.class)
                    .hasMessage("Order 1 is SHIPPED and can no longer be cancelled");

            login("alice", "CUSTOMER");
            assertThatThrownBy(() -> service.cancelOrder(1L)).isInstanceOf(ConflictException.class);

            verifyNoInteractions(inventoryClient, eventPublisher);
        }

        @Test
        void cancelAfterTheShipGateIsRefused() {
            Orders order = existing(1L, "alice", OrderStatus.CONFIRMED, item(10L, 2));
            service.shipOrder(1L, null);

            login("manager", "MANAGER");
            assertThatThrownBy(() -> service.cancelOrder(1L)).isInstanceOf(ConflictException.class);

            assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
            verifyNoInteractions(inventoryClient);
        }
    }

    // ------------------------------------------------------------------ cancel / delete & ownership

    @Test
    void ownerCancelsPlacedOrderAndStockIsReleasedUnderOneAttemptKey() {
        login("alice", "CUSTOMER");
        existing(1L, "alice", OrderStatus.PLACED, item(10L, 2), item(11L, 1));

        assertThat(service.cancelOrder(1L).status()).isEqualTo(OrderStatus.CANCELLED);

        verify(inventoryClient).releaseStock(eq(10L), qty(2));
        verify(inventoryClient).releaseStock(eq(11L), qty(1));
        String key = attemptKey("cnl");
        assertThat(inventoryCalls()).containsExactly("release 10 " + key + "-0", "release 11 " + key + "-1");
        ArgumentCaptor<StockChangeRequest> captor = ArgumentCaptor.forClass(StockChangeRequest.class);
        verify(inventoryClient, times(2)).releaseStock(anyLong(), captor.capture());
        assertThat(captor.getAllValues()).allSatisfy(r -> {
            assertThat(r.performedBy()).isEqualTo("order-service");
            assertThat(r.notes()).isEqualTo("Order #1 cancelled");
        });
        assertThat(publishedEvent().eventType()).isEqualTo(OrderEventType.CANCELLED);
    }

    @Test
    void ownerCannotCancelConfirmedOrder() {
        login("alice", "CUSTOMER");
        existing(1L, "alice", OrderStatus.CONFIRMED, item(10L, 2));

        assertThatThrownBy(() -> service.cancelOrder(1L)).isInstanceOf(ConflictException.class);
        verifyNoInteractions(inventoryClient, eventPublisher);
    }

    @Test
    void customerCannotTouchSomeoneElsesOrder() {
        login("mallory", "CUSTOMER");
        Orders order = existing(1L, "alice", OrderStatus.PLACED, item(10L, 2));
        when(ordersRepo.findById(1L)).thenReturn(Optional.of(order));

        assertThatThrownBy(() -> service.cancelOrder(1L)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.getOrder(1L)).isInstanceOf(ResourceNotFoundException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PLACED);
        verifyNoInteractions(inventoryClient, eventPublisher);
    }

    @Test
    void staffCanReadAnyOrder() {
        login("finance", "FINANCE");
        Orders order = order(1L, "alice", OrderStatus.PLACED);
        when(ordersRepo.findById(1L)).thenReturn(Optional.of(order));
        assertThat(service.getOrder(1L).customerid()).isEqualTo("alice");
    }

    @Test
    void serviceTokenCanReadAnyOrder() {
        login("shipment-service", "SERVICE");
        Orders order = order(1L, "alice", OrderStatus.CONFIRMED);
        order.setShippingAddress("1 Main St");
        when(ordersRepo.findById(1L)).thenReturn(Optional.of(order));

        OrderResponse read = service.getOrder(1L);
        assertThat(read.customerid()).isEqualTo("alice");
        assertThat(read.status()).isEqualTo(OrderStatus.CONFIRMED);
        assertThat(read.shippingAddress()).isEqualTo("1 Main St");
    }

    @Test
    void managerCancelsConfirmedOrderButNotShippedOne() {
        login("manager", "MANAGER");
        existing(1L, "alice", OrderStatus.CONFIRMED, item(10L, 3));
        existing(2L, "alice", OrderStatus.SHIPPED, item(10L, 1));

        assertThat(service.cancelOrder(1L).status()).isEqualTo(OrderStatus.CANCELLED);
        verify(inventoryClient).releaseStock(eq(10L), qty(3));

        assertThatThrownBy(() -> service.cancelOrder(2L)).isInstanceOf(ConflictException.class);
        verify(inventoryClient, times(1)).releaseStock(anyLong(), any());
    }

    @Test
    void failedReleaseDuringCancelVoidsEveryReleaseAndKeepsOrder() {
        login("manager", "MANAGER");
        existing(1L, "alice", OrderStatus.PLACED, item(10L, 2), item(11L, 1));
        lenient().doThrow(feignError(503, "")).when(inventoryClient).releaseStock(eq(11L), any());

        assertThatThrownBy(() -> service.cancelOrder(1L)).isInstanceOf(ServiceUnavailableException.class);

        String key = attemptKey("cnl");
        assertThat(inventoryCalls()).containsExactly("release 10 " + key + "-0", "release 11 " + key + "-1",
                "void 11 " + key + "-1", "void 10 " + key + "-0");
        verify(inventoryClient, never()).reduceStock(anyLong(), any());
        verify(txManager).rollback(any());
        verify(txManager, never()).commit(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void releaseTimeoutDuringCancelVoidsEveryLine() {
        login("manager", "MANAGER");
        existing(1L, "alice", OrderStatus.CONFIRMED, item(10L, 2), item(11L, 1), item(12L, 4));
        lenient().doThrow(readTimeout()).when(inventoryClient).releaseStock(eq(11L), any());

        assertThatThrownBy(() -> service.cancelOrder(1L))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessage("Cannot return stock for product 11: inventory-service is unavailable");

        String key = attemptKey("cnl");
        assertThat(inventoryCalls()).containsExactly("release 10 " + key + "-0", "release 11 " + key + "-1",
                "void 12 " + key + "-2", "void 11 " + key + "-1", "void 10 " + key + "-0");
        verify(txManager, never()).commit(any());
    }

    @Test
    void commitFailureAfterCancelVoidsTheReleases() {
        login("manager", "MANAGER");
        existing(1L, "alice", OrderStatus.PLACED, item(10L, 2), item(11L, 1));
        doThrow(new TransactionSystemException("commit failed")).when(txManager).commit(any());

        assertThatThrownBy(() -> service.cancelOrder(1L)).isInstanceOf(TransactionSystemException.class);

        String key = attemptKey("cnl");
        assertThat(inventoryCalls()).containsExactly("release 10 " + key + "-0", "release 11 " + key + "-1",
                "void 11 " + key + "-1", "void 10 " + key + "-0");
        verify(inventoryClient, never()).reduceStock(anyLong(), any());
    }

    @Test
    void cancelSkipsALineWhoseInventoryRecordIsGone() {
        login("manager", "MANAGER");
        existing(1L, "alice", OrderStatus.PLACED, item(10L, 2), item(11L, 1));
        lenient().doThrow(feignError(404, "")).when(inventoryClient).releaseStock(eq(10L), any());

        assertThat(service.cancelOrder(1L).status()).isEqualTo(OrderStatus.CANCELLED);

        verify(inventoryClient).releaseStock(eq(11L), qty(1));
        verify(inventoryClient, never()).voidOperation(any());
    }

    @Test
    void deleteOfActiveOrderReleasesStockAndPublishesCancelled() {
        login("admin", "ADMIN");
        Orders order = existing(1L, "alice", OrderStatus.CONFIRMED, item(10L, 2));

        assertThat(service.deleteOrder(1L)).contains("stock released");

        verify(inventoryClient).releaseStock(eq(10L), qty(2));
        assertThat(inventoryCalls()).containsExactly("release 10 " + attemptKey("del") + "-0");
        verify(ordersRepo).delete(order);
        OrderEvent event = publishedEvent();
        assertThat(event.eventType()).isEqualTo(OrderEventType.CANCELLED);
        assertThat(event.status()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void failedReleaseDuringDeleteVoidsEveryLineAndKeepsTheOrder() {
        login("admin", "ADMIN");
        Orders order = existing(1L, "alice", OrderStatus.PLACED, item(10L, 2), item(11L, 1));
        lenient().doThrow(readTimeout()).when(inventoryClient).releaseStock(eq(10L), any());

        assertThatThrownBy(() -> service.deleteOrder(1L)).isInstanceOf(ServiceUnavailableException.class);

        String key = attemptKey("del");
        assertThat(inventoryCalls()).containsExactly("release 10 " + key + "-0",
                "void 11 " + key + "-1", "void 10 " + key + "-0");
        verify(ordersRepo, never()).delete(order);
        verify(txManager, never()).commit(any());
    }

    @Test
    void deleteOfDeliveredOrderDoesNotTouchStock() {
        login("admin", "ADMIN");
        Orders order = existing(1L, "alice", OrderStatus.DELIVERED, item(10L, 2));

        service.deleteOrder(1L);

        verify(ordersRepo).delete(order);
        verifyNoInteractions(inventoryClient, eventPublisher);
    }

    // ------------------------------------------------------------------ shipment-events

    @Test
    void dispatchedShipmentMovesConfirmedOrderToShipped() {
        Orders order = existing(1L, "alice", OrderStatus.CONFIRMED);

        service.applyShipmentEvent(shipment("DISPATCHED", 1L, "delivery"));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(order.getDeliveryboyid()).isEqualTo("delivery");
        assertThat(publishedEvent().eventType()).isEqualTo(OrderEventType.SHIPPED);
    }

    @Test
    void dispatchedShipmentForShippedOrderIsANoOp() {
        Orders order = existing(1L, "alice", OrderStatus.SHIPPED);

        service.applyShipmentEvent(shipment("DISPATCHED", 1L, "delivery"));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.SHIPPED);
        assertThat(order.getDeliveryboyid()).isNull();
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void shipmentEventsOnlyApplyFromAllowedStatuses() {
        Orders placed = existing(1L, "alice", OrderStatus.PLACED);
        Orders cancelled = existing(2L, "alice", OrderStatus.CANCELLED);

        service.applyShipmentEvent(shipment("IN_TRANSIT", 1L, null));
        service.applyShipmentEvent(shipment("DELIVERED", 2L, null));

        assertThat(placed.getStatus()).isEqualTo(OrderStatus.PLACED);
        assertThat(cancelled.getStatus()).isEqualTo(OrderStatus.CANCELLED);
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void deliveredShipmentIsIdempotent() {
        Orders order = existing(1L, "alice", OrderStatus.CONFIRMED);

        service.applyShipmentEvent(shipment("DELIVERED", 1L, null));
        service.applyShipmentEvent(shipment("DELIVERED", 1L, null));

        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
        verify(eventPublisher, times(1)).publish(eq(TOPIC), eq(1L), any());
    }

    @Test
    void shipmentEventForUnknownOrderOrIrrelevantTypeIsIgnored() {
        when(ordersRepo.findByIdForUpdate(5L)).thenReturn(Optional.empty());

        service.applyShipmentEvent(shipment("DISPATCHED", 5L, null));
        service.applyShipmentEvent(shipment("ASSIGNED", 6L, null));
        service.applyShipmentEvent(shipment("DELIVERED", null, null));

        verify(ordersRepo, never()).findByIdForUpdate(6L);
        verifyNoInteractions(eventPublisher);
    }

    // ------------------------------------------------------------------ helpers

    private static void login(String username, String... roles) {
        AuthUser user = new AuthUser(username, null, List.of(roles));
        var authorities = Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, "token", authorities));
    }

    private void stubProducts(Long... ids) {
        for (Long id : ids) {
            when(productClient.getProductById(id)).thenReturn(new ProductDTO(id, "Product " + id, new BigDecimal("1.25")));
        }
    }

    private void stubSave() {
        when(ordersRepo.save(any(Orders.class))).thenAnswer(inv -> {
            Orders o = inv.getArgument(0);
            o.setId(42L);
            return o;
        });
    }

    private Orders existing(Long id, String customer, OrderStatus status, OrderItem... items) {
        Orders order = order(id, customer, status, items);
        when(ordersRepo.findByIdForUpdate(id)).thenReturn(Optional.of(order));
        return order;
    }

    private static Orders order(Long id, String customer, OrderStatus status, OrderItem... items) {
        Orders order = new Orders();
        order.setId(id);
        order.setCustomerid(customer);
        order.setStatus(status);
        order.setTotalAmount(BigDecimal.TEN);
        for (OrderItem item : items) {
            order.addItem(item);
        }
        return order;
    }

    private static OrderItem item(Long productId, int quantity) {
        return OrderItem.of(productId, "P" + productId, quantity, BigDecimal.ONE);
    }

    private static OrderItemRequest line(Long productId, int quantity) {
        return new OrderItemRequest(productId, quantity);
    }

    private static CreateOrderRequest request(OrderItemRequest... lines) {
        return new CreateOrderRequest(List.of(lines), "1 Main St", null, null);
    }

    private static UserAccount account(String id, String role, boolean active) {
        return new UserAccount(id, role, role.toLowerCase(), active, null);
    }

    private static ShipmentEvent shipment(String type, Long orderId, String agent) {
        return new ShipmentEvent(type, 7L, "SHP-1", orderId, "alice", type, agent);
    }

    private static StockChangeRequest qty(int quantity) {
        return org.mockito.ArgumentMatchers.argThat(r -> r != null && r.quantity() == quantity);
    }

    /** Every call made to inventory-service, in order, as "reduce|release|void <productId> <operationId>". */
    private List<String> inventoryCalls() {
        return Mockito.mockingDetails(inventoryClient).getInvocations().stream().map(inv -> {
            Object[] args = inv.getArguments();
            return switch (inv.getMethod().getName()) {
                case "reduceStock" -> "reduce " + args[0] + " " + ((StockChangeRequest) args[1]).operationId();
                case "releaseStock" -> "release " + args[0] + " " + ((StockChangeRequest) args[1]).operationId();
                case "voidOperation" -> "void " + ((VoidOperationRequest) args[0]).productId() + " "
                        + ((VoidOperationRequest) args[0]).operationId();
                default -> inv.getMethod().getName();
            };
        }).toList();
    }

    /** The random key of the (single) attempt seen by inventory-service, checked to be {@code <prefix>-<uuid>}. */
    private String attemptKey(String prefix) {
        String first = inventoryCalls().get(0);
        String operationId = first.substring(first.lastIndexOf(' ') + 1);
        String key = operationId.substring(0, operationId.lastIndexOf('-'));
        assertThat(key).matches(prefix + "-" + UUID_RE);
        return key;
    }

    private OrderEvent publishedEvent() {
        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher).publish(eq(TOPIC), any(), captor.capture());
        return (OrderEvent) captor.getValue();
    }

    static FeignException feignError(int status, String body) {
        Request request = Request.create(Request.HttpMethod.PUT, "http://inventory-service/inventory",
                Map.of(), null, StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(status).reason("error").request(request)
                .headers(Map.of()).body(body, StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("InventoryClient#call", response);
    }

    /** What Feign throws when the read timeout expires: status -1, the outcome of the call is unknown. */
    static RetryableException readTimeout() {
        Request request = Request.create(Request.HttpMethod.PUT, "http://inventory-service/inventory",
                Map.of(), null, StandardCharsets.UTF_8, null);
        return new RetryableException(-1, "Read timed out executing PUT http://inventory-service/inventory",
                Request.HttpMethod.PUT, (Date) null, request);
    }
}
