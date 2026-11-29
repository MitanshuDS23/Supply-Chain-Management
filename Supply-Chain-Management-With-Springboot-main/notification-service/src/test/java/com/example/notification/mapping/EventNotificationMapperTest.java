package com.example.notification.mapping;

import com.example.common.security.AuthUser;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import com.example.notification.events.BillingEvent;
import com.example.notification.events.InventoryEvent;
import com.example.notification.events.OrderEvent;
import com.example.notification.events.ProcurementEvent;
import com.example.notification.events.ProductEvent;
import com.example.notification.events.ShipmentEvent;
import com.example.notification.events.WarehouseEvent;
import com.fasterxml.jackson.databind.node.TextNode;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EventNotificationMapperTest {

    private static final TextNode TS = TextNode.valueOf("2026-11-16T10:00:00Z");

    private final EventNotificationMapper mapper = new EventNotificationMapper();

    private static List<String> recipients(List<NotificationDraft> drafts) {
        return drafts.stream().map(NotificationDraft::recipient).toList();
    }

    // ------------------------------------------------------------ inventory

    @Test
    void lowStockAlertGoesToManagersAndProcurementAsWarning() {
        List<NotificationDraft> drafts = mapper.fromInventory(new InventoryEvent("LOW_STOCK_ALERT", "1", "Milk", "4",
                "10", "-6", "SALE", TS));
        assertThat(recipients(drafts)).containsExactly("ROLE:MANAGER", "ROLE:PROCUREMENT_OFFICER");
        assertThat(drafts).allSatisfy(d -> {
            assertThat(d.type()).isEqualTo(NotificationType.LOW_STOCK);
            assertThat(d.severity()).isEqualTo(NotificationSeverity.WARNING);
            assertThat(d.referenceType()).isEqualTo("PRODUCT");
            assertThat(d.referenceId()).isEqualTo("1");
            assertThat(d.title()).contains("Milk");
            assertThat(d.message()).contains("4").contains("10");
        });
    }

    @Test
    void outOfStockIsCritical() {
        List<NotificationDraft> drafts = mapper.fromInventory(new InventoryEvent("OUT_OF_STOCK", "1", "Milk", "0",
                "10", "-4", "SALE", TS));
        assertThat(drafts).isNotEmpty().allSatisfy(d -> assertThat(d.severity()).isEqualTo(NotificationSeverity.CRITICAL));
        assertThat(recipients(drafts)).contains("ROLE:MANAGER", "ROLE:PROCUREMENT_OFFICER");
    }

    @Test
    void routineStockUpdatesAndUnknownTypesProduceNothing() {
        assertThat(mapper.fromInventory(new InventoryEvent("STOCK_UPDATED", "1", "Milk", "40", "10", "5", "RESTOCK",
                TS))).isEmpty();
        assertThat(mapper.fromOrder(new OrderEvent("SOMETHING_NEW", "7", "customer", null, null, null, TS))).isEmpty();
        assertThat(mapper.fromInventory(new InventoryEvent(null, "1", "Milk", "4", "10", null, null, TS))).isEmpty();
    }

    // ------------------------------------------------------------ orders & shipments go to the customer

    @Test
    void orderEventsGoToTheCustomer() {
        for (String type : List.of("CONFIRMED", "SHIPPED", "DELIVERED", "CANCELLED")) {
            List<NotificationDraft> drafts = mapper.fromOrder(new OrderEvent(type, "7", "customer", type,
                    new BigDecimal("25.0"), "addr", TS));
            assertThat(recipients(drafts)).as(type).containsExactly("customer");
            assertThat(drafts.get(0).type()).isEqualTo(NotificationType.ORDER);
            assertThat(drafts.get(0).referenceType()).isEqualTo("ORDER");
            assertThat(drafts.get(0).referenceId()).isEqualTo("7");
        }
        assertThat(mapper.fromOrder(new OrderEvent("CANCELLED", "7", "customer", null, null, null, TS)).get(0)
                .severity()).isEqualTo(NotificationSeverity.WARNING);
    }

    @Test
    void newOrderAlsoAlertsWarehouseStaff() {
        List<NotificationDraft> drafts = mapper.fromOrder(new OrderEvent("CREATED", "7", "customer", "PLACED",
                new BigDecimal("25"), "addr", TS));
        assertThat(recipients(drafts)).containsExactly("customer", "ROLE:WAREHOUSE_STAFF");
        assertThat(drafts.get(0).message()).contains("25.00");
    }

    @Test
    void absurdlyLongRecipientIsSkipped() {
        assertThat(mapper.fromOrder(new OrderEvent("CONFIRMED", "7", "x".repeat(151), null, null, null, TS)))
                .isEmpty();
    }

    @Test
    void orderEventWithoutCustomerOnlyReachesRoles() {
        assertThat(recipients(mapper.fromOrder(new OrderEvent("CONFIRMED", "7", null, null, null, null, TS))))
                .isEmpty();
    }

    @Test
    void shipmentEventsGoToTheCustomerAndAssignmentToTheAgent() {
        List<NotificationDraft> created = mapper.fromShipment(new ShipmentEvent("CREATED", "5", "SHP-20261116-ABC123",
                "7", "customer", "PENDING", null, TS));
        assertThat(recipients(created)).containsExactly("customer");
        assertThat(created.get(0).message()).contains("SHP-20261116-ABC123");
        assertThat(created.get(0).referenceType()).isEqualTo("SHIPMENT");
        assertThat(created.get(0).referenceId()).isEqualTo("5");

        List<NotificationDraft> assigned = mapper.fromShipment(new ShipmentEvent("ASSIGNED", "5",
                "SHP-20261116-ABC123", "7", "customer", "ASSIGNED", "delivery", TS));
        assertThat(recipients(assigned)).containsExactly("customer", "delivery");

        List<NotificationDraft> failed = mapper.fromShipment(new ShipmentEvent("FAILED", "5", "SHP-1", "7",
                "customer", "FAILED", "delivery", TS));
        assertThat(recipients(failed)).containsExactly("customer", "ROLE:WAREHOUSE_STAFF");
        assertThat(failed).allSatisfy(d -> assertThat(d.severity()).isEqualTo(NotificationSeverity.WARNING));

        for (String type : List.of("DISPATCHED", "IN_TRANSIT", "OUT_FOR_DELIVERY", "DELIVERED", "CANCELLED")) {
            assertThat(recipients(mapper.fromShipment(new ShipmentEvent(type, "5", "SHP-1", "7", "customer", type,
                    "delivery", TS)))).as(type).containsExactly("customer");
        }
    }

    // ------------------------------------------------------------ procurement, billing, warehouse, product

    @Test
    void purchaseOrderEventsGoToProcurementOfficers() {
        List<NotificationDraft> created = mapper.fromProcurement(new ProcurementEvent("PO_CREATED", "3",
                "PO-20261116-0003", "SUP-1001", "DRAFT", new BigDecimal("500"), true, TS));
        assertThat(recipients(created)).containsExactly("ROLE:PROCUREMENT_OFFICER");
        assertThat(created.get(0).severity()).isEqualTo(NotificationSeverity.WARNING);
        assertThat(created.get(0).referenceType()).isEqualTo("PURCHASE_ORDER");

        assertThat(recipients(mapper.fromProcurement(new ProcurementEvent("PO_SUBMITTED", "3", "PO-1", "SUP-1001",
                null, null, false, TS)))).containsExactly("ROLE:PROCUREMENT_OFFICER", "ROLE:MANAGER");
        assertThat(recipients(mapper.fromProcurement(new ProcurementEvent("PO_SENT", "3", "PO-1", "SUP-1001",
                null, null, false, TS)))).containsExactly("ROLE:PROCUREMENT_OFFICER", "SUP-1001");
        for (String type : List.of("PO_APPROVED", "PO_PARTIALLY_RECEIVED", "PO_RECEIVED", "PO_CANCELLED")) {
            assertThat(recipients(mapper.fromProcurement(new ProcurementEvent(type, "3", "PO-1", "SUP-1001", null,
                    null, false, TS)))).as(type).containsExactly("ROLE:PROCUREMENT_OFFICER");
        }
    }

    @Test
    void billingEventsGoToFinanceAndTheParty() {
        for (String type : List.of("INVOICE_CREATED", "PAYMENT_RECEIVED", "INVOICE_PAID", "INVOICE_OVERDUE",
                "INVOICE_CANCELLED")) {
            List<NotificationDraft> drafts = mapper.fromBilling(new BillingEvent(type, "4", "INV-20261116-00004",
                    "SALES", "7", null, "customer", new BigDecimal("29.5"), new BigDecimal("0"), TS));
            assertThat(recipients(drafts)).as(type).containsExactly("ROLE:FINANCE", "customer");
            assertThat(drafts).allSatisfy(d -> {
                assertThat(d.type()).isEqualTo(NotificationType.BILLING);
                assertThat(d.referenceType()).isEqualTo("INVOICE");
                assertThat(d.referenceId()).isEqualTo("4");
                assertThat(d.title()).contains("INV-20261116-00004");
            });
        }
        assertThat(mapper.fromBilling(new BillingEvent("INVOICE_OVERDUE", "4", "INV-1", "SALES", "7", null,
                "customer", BigDecimal.TEN, BigDecimal.TEN, TS)).get(0).severity()).isEqualTo(NotificationSeverity.WARNING);
    }

    @Test
    void warehouseEventsGoToWarehouseStaff() {
        List<NotificationDraft> transfer = mapper.fromWarehouse(new WarehouseEvent("TRANSFER_REQUESTED", "1",
                "WH-NORTH", "2", "1", "20", null, TS));
        assertThat(recipients(transfer)).containsExactly("ROLE:WAREHOUSE_STAFF");
        assertThat(transfer.get(0).referenceType()).isEqualTo("TRANSFER");
        assertThat(transfer.get(0).referenceId()).isEqualTo("2");

        List<NotificationDraft> capacity = mapper.fromWarehouse(new WarehouseEvent("CAPACITY_WARNING", "1",
                "WH-NORTH", null, null, null, "WH-NORTH is 95% full", TS));
        assertThat(recipients(capacity)).containsExactly("ROLE:WAREHOUSE_STAFF", "ROLE:MANAGER");
        assertThat(capacity.get(0).message()).isEqualTo("WH-NORTH is 95% full");
        assertThat(capacity.get(0).referenceType()).isEqualTo("WAREHOUSE");
        assertThat(capacity.get(0).severity()).isEqualTo(NotificationSeverity.WARNING);
    }

    @Test
    void productEvents() {
        List<NotificationDraft> created = mapper.fromProduct(new ProductEvent("CREATED", "1", "Milk", "Dairy",
                new BigDecimal("2.5"), "SUP-1001", TS));
        assertThat(recipients(created)).containsExactly("ROLE:MANAGER", "ROLE:PROCUREMENT_OFFICER");
        assertThat(created.get(0).type()).isEqualTo(NotificationType.PRODUCT);
        assertThat(created.get(0).message()).contains("Milk").contains("Dairy").contains("2.50");
        assertThat(mapper.fromProduct(new ProductEvent("DELETED", "1", "Milk", null, null, null, TS)).get(0)
                .severity()).isEqualTo(NotificationSeverity.WARNING);
    }

    // ------------------------------------------------------------ recipients / visibility

    @Test
    void unlinkedSupplierAccountHasNoPartyRecipient() {
        AuthUser unlinked = new AuthUser("SUP-1003", null, List.of("SUPPLIER"));
        assertThat(unlinked.hasParty()).isFalse();
        assertThat(Recipients.visibleTo(unlinked)).containsExactly("SUP-1003", "ROLE:SUPPLIER");
        assertThat(Recipients.visibleTo("SUP-1003", AuthUser.UNLINKED_SUPPLIER, List.of("SUPPLIER")))
                .containsExactly("SUP-1003", "ROLE:SUPPLIER");

        AuthUser linked = new AuthUser("acme-login", null, List.of("SUPPLIER"), "SUP-1001");
        assertThat(Recipients.visibleTo(linked)).containsExactly("acme-login", "SUP-1001", "ROLE:SUPPLIER");
        assertThat(Recipients.visibleTo(new AuthUser("customer", null, List.of("CUSTOMER"))))
                .containsExactly("customer", "ROLE:CUSTOMER");
    }

    @Test
    void userSeesOwnUsernameAndEachRole() {
        assertThat(Recipients.visibleTo("manager", List.of("MANAGER", "FINANCE")))
                .containsExactly("manager", "ROLE:MANAGER", "ROLE:FINANCE");
        assertThat(Recipients.visibleTo("customer", List.of("CUSTOMER"))).doesNotContain("ROLE:MANAGER");
        // a supplier login linked to its supplier record also sees notifications addressed to that record
        assertThat(Recipients.visibleTo("supplier", "SUP-1001", List.of("SUPPLIER")))
                .containsExactly("supplier", "SUP-1001", "ROLE:SUPPLIER");
        assertThat(Recipients.visibleTo("customer", "customer", List.of("CUSTOMER")))
                .containsExactly("customer", "ROLE:CUSTOMER");
        assertThat(Recipients.isRoleRecipient("ROLE:FINANCE")).isTrue();
        assertThat(Recipients.isRoleRecipient("finance")).isFalse();
    }
}
