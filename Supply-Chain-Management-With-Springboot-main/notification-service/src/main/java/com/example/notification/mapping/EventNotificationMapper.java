package com.example.notification.mapping;

import com.example.common.security.Roles;
import com.example.notification.domain.Notification;
import com.example.notification.domain.NotificationSeverity;
import com.example.notification.domain.NotificationType;
import com.example.notification.events.BillingEvent;
import com.example.notification.events.InventoryEvent;
import com.example.notification.events.OrderEvent;
import com.example.notification.events.ProcurementEvent;
import com.example.notification.events.ProductEvent;
import com.example.notification.events.ShipmentEvent;
import com.example.notification.events.WarehouseEvent;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static com.example.notification.domain.NotificationSeverity.CRITICAL;
import static com.example.notification.domain.NotificationSeverity.INFO;
import static com.example.notification.domain.NotificationSeverity.WARNING;

/**
 * Decides who is told what about each platform event: it turns an event into notification drafts
 * (title, message, recipients). It only builds texts, nothing is saved or sent here. Event types that need
 * no notification (for example STOCK_UPDATED) give an empty list.
 */
@Component
public class EventNotificationMapper {

    private static final String MANAGER = Recipients.role(Roles.MANAGER);
    private static final String PROCUREMENT = Recipients.role(Roles.PROCUREMENT_OFFICER);
    private static final String WAREHOUSE = Recipients.role(Roles.WAREHOUSE_STAFF);
    private static final String FINANCE = Recipients.role(Roles.FINANCE);

    // ---------------------------------------------------------------- product-events

    public List<NotificationDraft> fromProduct(ProductEvent event) {
        String name = text(event.name(), "Product #" + event.productId());
        Builder builder = new Builder(NotificationType.PRODUCT, "PRODUCT", event.productId());
        switch (event.type()) {
            case "CREATED" -> {
                // category, price and supplier are mentioned only when the event has them
                String category = blank(event.category()) ? "" : " (" + event.category() + ")";
                String price = event.price() == null ? "" : " at " + money(event.price());
                String supplier = blank(event.supplierId()) ? "" : ", supplied by " + event.supplierId();
                builder.to(INFO, "New product: " + name,
                        "Product '" + name + "'" + category + " was added to the catalog" + price + supplier + ".",
                        MANAGER, PROCUREMENT);
            }
            case "UPDATED" -> {
                String price = event.price() == null ? "" : "; price " + money(event.price());
                builder.to(INFO, "Product updated: " + name, "Product '" + name + "' was updated" + price + ".",
                        PROCUREMENT);
            }
            case "DELETED" -> builder.to(WARNING, "Product removed: " + name,
                    "Product '" + name + "' was removed from the catalog.", MANAGER, PROCUREMENT, WAREHOUSE);
            default -> {
                // nothing to tell
            }
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- inventory-events

    public List<NotificationDraft> fromInventory(InventoryEvent event) {
        String name = text(event.productName(), "Product #" + event.productId());
        Builder builder = new Builder(NotificationType.LOW_STOCK, "PRODUCT", event.productId());
        switch (event.type()) {
            case "LOW_STOCK_ALERT" -> builder.to(WARNING, "Low stock: " + name,
                    name + " is running low: " + text(event.quantity(), "?") + " left (reorder level "
                            + text(event.threshold(), "?") + "). Consider reordering.",
                    MANAGER, PROCUREMENT);
            case "OUT_OF_STOCK" -> builder.to(CRITICAL, "Out of stock: " + name,
                    name + " is out of stock (reorder level " + text(event.threshold(), "?")
                            + "). Orders cannot be fulfilled until it is replenished.",
                    MANAGER, PROCUREMENT, WAREHOUSE);
            default -> {
                // STOCK_UPDATED and others: too frequent to notify
            }
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- order-events

    public List<NotificationDraft> fromOrder(OrderEvent event) {
        String order = "Order #" + event.orderId();
        String customer = event.customerId();
        Builder builder = new Builder(NotificationType.ORDER, "ORDER", event.orderId());
        switch (event.type()) {
            case "CREATED" -> {
                builder.to(INFO, order + " placed", "Your order #" + event.orderId()
                        + (event.totalAmount() == null ? "" : " (total " + money(event.totalAmount()) + ")")
                        + " has been placed and is awaiting confirmation.", customer);
                builder.to(INFO, "New order #" + event.orderId(), order + " from " + text(customer, "a customer")
                        + " is waiting to be confirmed.", WAREHOUSE);
            }
            case "CONFIRMED" -> builder.to(INFO, order + " confirmed",
                    "Your order #" + event.orderId() + " has been confirmed and is being prepared for shipment.",
                    customer);
            case "SHIPPED" -> builder.to(INFO, order + " shipped", "Your order #" + event.orderId() + " is on its way.",
                    customer);
            case "DELIVERED" -> builder.to(INFO, order + " delivered",
                    "Your order #" + event.orderId() + " has been delivered. Thank you for your purchase!", customer);
            case "CANCELLED" -> builder.to(WARNING, order + " cancelled",
                    "Your order #" + event.orderId() + " has been cancelled.", customer);
            default -> {
                // unknown order event
            }
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- procurement-events

    public List<NotificationDraft> fromProcurement(ProcurementEvent event) {
        String po = text(event.poNumber(), "#" + event.purchaseOrderId());
        String supplier = text(event.supplierId(), "the supplier");
        String total = event.totalAmount() == null ? "" : " (total " + money(event.totalAmount()) + ")";
        Builder builder = new Builder(NotificationType.PROCUREMENT, "PURCHASE_ORDER", event.purchaseOrderId());
        switch (event.type()) {
            case "PO_CREATED" -> {
                if (Boolean.TRUE.equals(event.autoGenerated())) {
                    builder.to(WARNING, "Auto-generated purchase order " + po,
                            "Draft purchase order " + po + " for " + supplier + total
                                    + " was generated automatically because stock is low. Review and submit it.",
                            PROCUREMENT);
                } else {
                    builder.to(INFO, "Purchase order " + po + " created",
                            "Purchase order " + po + " for " + supplier + total + " was created.", PROCUREMENT);
                }
            }
            case "PO_SUBMITTED" -> builder.to(INFO, "Purchase order " + po + " awaiting approval",
                    "Purchase order " + po + " for " + supplier + total + " was submitted for approval.",
                    PROCUREMENT, MANAGER);
            case "PO_APPROVED" -> builder.to(INFO, "Purchase order " + po + " approved",
                    "Purchase order " + po + " was approved and can be sent to " + supplier + ".", PROCUREMENT);
            case "PO_SENT" -> {
                builder.to(INFO, "Purchase order " + po + " sent",
                        "Purchase order " + po + " was sent to " + supplier + ".", PROCUREMENT);
                builder.to(INFO, "New purchase order " + po,
                        "You have received purchase order " + po + total + ". Please confirm delivery details.",
                        event.supplierId());
            }
            case "PO_PARTIALLY_RECEIVED" -> builder.to(INFO, "Purchase order " + po + " partially received",
                    "Part of purchase order " + po + " from " + supplier + " has been received.", PROCUREMENT);
            case "PO_RECEIVED" -> builder.to(INFO, "Purchase order " + po + " received",
                    "Purchase order " + po + " from " + supplier + " has been fully received.", PROCUREMENT);
            case "PO_CANCELLED" -> builder.to(WARNING, "Purchase order " + po + " cancelled",
                    "Purchase order " + po + " for " + supplier + " was cancelled.", PROCUREMENT);
            default -> {
                // unknown procurement event
            }
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- warehouse-events

    public List<NotificationDraft> fromWarehouse(WarehouseEvent event) {
        String warehouse = text(event.warehouseCode(), "#" + event.warehouseId());
        String transfer = "Transfer #" + event.transferId();
        String what = text(event.quantity(), "?") + " unit(s) of product #" + event.productId();
        Builder transferBuilder = new Builder(NotificationType.WAREHOUSE, "TRANSFER", event.transferId());
        switch (event.type()) {
            case "TRANSFER_REQUESTED" -> transferBuilder.to(INFO, transfer + " requested",
                    text(event.message(), transfer + " of " + what + " was requested (warehouse " + warehouse + ")."),
                    WAREHOUSE);
            case "TRANSFER_DISPATCHED" -> transferBuilder.to(INFO, transfer + " dispatched",
                    text(event.message(), transfer + " of " + what + " left warehouse " + warehouse + "."), WAREHOUSE);
            case "TRANSFER_COMPLETED" -> transferBuilder.to(INFO, transfer + " completed",
                    text(event.message(), transfer + " of " + what + " was completed (warehouse " + warehouse + ")."),
                    WAREHOUSE);
            case "TRANSFER_CANCELLED" -> transferBuilder.to(WARNING, transfer + " cancelled",
                    text(event.message(), transfer + " of " + what + " was cancelled."), WAREHOUSE);
            case "CAPACITY_WARNING" -> {
                return new Builder(NotificationType.WAREHOUSE, "WAREHOUSE", event.warehouseId())
                        .to(WARNING, "Capacity warning: warehouse " + warehouse,
                                text(event.message(), "Warehouse " + warehouse + " is close to its capacity."),
                                WAREHOUSE, MANAGER)
                        .build();
            }
            default -> {
                // unknown warehouse event
            }
        }
        return transferBuilder.build();
    }

    // ---------------------------------------------------------------- shipment-events

    public List<NotificationDraft> fromShipment(ShipmentEvent event) {
        String tracking = text(event.trackingNumber(), "#" + event.shipmentId());
        String order = "order #" + event.orderId();
        String customer = event.customerId();
        Builder builder = new Builder(NotificationType.SHIPMENT, "SHIPMENT", event.shipmentId());
        switch (event.type()) {
            case "CREATED" -> builder.to(INFO, "Shipment created for " + order,
                    "A shipment was created for your " + order + ". Tracking number: " + tracking + ".", customer);
            case "ASSIGNED" -> {
                builder.to(INFO, "Shipment " + tracking + " assigned to a courier",
                        "Your shipment " + tracking + " (" + order + ") has been assigned to a delivery agent.",
                        customer);
                builder.to(INFO, "New delivery assignment: " + tracking,
                        "Shipment " + tracking + " (" + order + ") has been assigned to you.", event.deliveryAgentId());
            }
            case "DISPATCHED" -> builder.to(INFO, "Shipment " + tracking + " dispatched",
                    "Your shipment " + tracking + " (" + order + ") has left the warehouse.", customer);
            case "IN_TRANSIT" -> builder.to(INFO, "Shipment " + tracking + " in transit",
                    "Your shipment " + tracking + " (" + order + ") is in transit.", customer);
            case "OUT_FOR_DELIVERY" -> builder.to(INFO, "Shipment " + tracking + " out for delivery",
                    "Your shipment " + tracking + " (" + order + ") is out for delivery today.", customer);
            case "DELIVERED" -> builder.to(INFO, "Shipment " + tracking + " delivered",
                    "Your shipment " + tracking + " (" + order + ") has been delivered.", customer);
            case "FAILED" -> {
                builder.to(WARNING, "Delivery attempt failed for " + tracking,
                        "We could not deliver your shipment " + tracking + " (" + order + "). We will try again.",
                        customer);
                builder.to(WARNING, "Delivery failed: " + tracking,
                        "Delivery of shipment " + tracking + " (" + order + ") failed and needs to be reassigned.",
                        WAREHOUSE);
            }
            case "CANCELLED" -> builder.to(WARNING, "Shipment " + tracking + " cancelled",
                    "The shipment " + tracking + " for your " + order + " was cancelled.", customer);
            default -> {
                // unknown shipment event
            }
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- billing-events

    public List<NotificationDraft> fromBilling(BillingEvent event) {
        String invoice = text(event.invoiceNumber(), "#" + event.invoiceId());
        String balance = money(event.balanceDue());
        String party = event.partyId();
        Builder builder = new Builder(NotificationType.BILLING, "INVOICE", event.invoiceId());
        switch (event.type()) {
            case "INVOICE_CREATED" -> builder.to(INFO, "Invoice " + invoice + " issued",
                    text(event.invoiceType(), "An") + " invoice " + invoice + " for " + money(event.amount())
                            + " was issued to " + text(party, "the customer") + reference(event) + ".",
                    FINANCE, party);
            case "PAYMENT_RECEIVED" -> builder.to(INFO, "Payment received for " + invoice,
                    "A payment of " + money(event.amount()) + " was recorded on invoice " + invoice + ". Balance due: "
                            + balance + ".", FINANCE, party);
            case "INVOICE_PAID" -> builder.to(INFO, "Invoice " + invoice + " paid",
                    "Invoice " + invoice + " (" + money(event.amount()) + ") has been paid in full.", FINANCE, party);
            case "INVOICE_OVERDUE" -> builder.to(WARNING, "Invoice " + invoice + " is overdue",
                    "Invoice " + invoice + " is past its due date. Balance due: " + balance + ".", FINANCE, party);
            case "INVOICE_CANCELLED" -> builder.to(WARNING, "Invoice " + invoice + " cancelled",
                    "Invoice " + invoice + " (" + money(event.amount()) + ") was cancelled.", FINANCE, party);
            default -> {
                // unknown billing event
            }
        }
        return builder.build();
    }

    // ---------------------------------------------------------------- helpers

    private static String reference(BillingEvent event) {
        if (!blank(event.orderId())) {
            return " for order #" + event.orderId();
        }
        if (!blank(event.purchaseOrderId())) {
            return " for purchase order #" + event.purchaseOrderId();
        }
        return "";
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String text(String s, String fallback) {
        return blank(s) ? fallback : s.trim();
    }

    private static String money(BigDecimal amount) {
        return amount == null ? "?" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** Collects drafts for one event; blank and duplicate recipients are skipped. */
    private static final class Builder {
        private final NotificationType type;
        private final String referenceType;
        private final String referenceId;
        private final List<NotificationDraft> drafts = new ArrayList<>();
        private final Set<String> seen = new LinkedHashSet<>();

        Builder(NotificationType type, String referenceType, String referenceId) {
            this.type = type;
            this.referenceType = referenceType;
            this.referenceId = referenceId;
        }

        Builder to(NotificationSeverity severity, String title, String message, String... recipients) {
            for (String recipient : recipients) {
                if (!blank(recipient) && recipient.trim().length() <= Notification.MAX_RECIPIENT
                        && seen.add(recipient.trim())) {
                    drafts.add(new NotificationDraft(recipient.trim(), type, severity, title, message, referenceType,
                            referenceId));
                }
            }
            return this;
        }

        List<NotificationDraft> build() {
            return List.copyOf(drafts);
        }
    }
}
