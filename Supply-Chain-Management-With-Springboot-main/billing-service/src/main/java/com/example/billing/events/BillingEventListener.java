package com.example.billing.events;

import com.example.billing.client.OrderClient;
import com.example.billing.client.OrderDto;
import com.example.billing.client.PurchaseOrderClient;
import com.example.billing.client.PurchaseOrderDto;
import com.example.billing.service.InvoiceService;
import com.example.common.web.ApiException;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

/**
 * Listens to order and purchase order events and keeps the invoices in step with them:
 * <ul>
 * <li>order CONFIRMED: creates the SALES invoice of the order;</li>
 * <li>order CANCELLED: cancels the unpaid SALES invoice of the order;</li>
 * <li>purchase order PO_RECEIVED: creates the PURCHASE invoice of the purchase order.</li>
 * </ul>
 * Receiving the same event twice is harmless.
 *
 * <p>An event is only a hint, because anyone who can reach Kafka could send one. So before changing anything
 * the listener reads the order / purchase order from the service that owns it, and uses the party and the
 * amount of that record, never those of the event. The event is skipped with a WARN when the owner does not
 * know the record (404), when the record's status does not fit the event, or when the event names another
 * party, amount or PO number.
 *
 * <p>Errors: a business rejection (ApiException) and a refused insert (DataIntegrityViolationException, for
 * example because a manual invoice for the same order was created at the same moment) are only logged. Every
 * other exception, for example when the owning service is down, leaves the listener, so Kafka delivers the
 * record again.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class BillingEventListener {

    private final InvoiceService invoiceService;
    private final OrderClient orderClient;
    private final PurchaseOrderClient purchaseOrderClient;

    @KafkaListener(topics = "${kafka.topic.order}")
    public void onOrderEvent(OrderEvent event) {
        if (event == null || event.orderId() == null) {
            log.warn("Ignoring order event without orderId: {}", event);
            return;
        }
        String type = event.type();
        try {
            switch (type) {
                case "CONFIRMED" -> createInvoiceForConfirmedOrder(event);
                case "CANCELLED" -> cancelInvoicesOfCancelledOrder(event);
                default -> log.debug("Order event {} for order {} needs no billing action", type, event.orderId());
            }
        } catch (DataIntegrityViolationException e) {
            // The database refused the insert. If the order has an invoice now, somebody else created it first.
            if (invoiceService.hasSalesInvoiceForOrder(event.orderId())) {
                log.info("Invoice for order {} already exists (concurrent create); event {} ignored",
                        event.orderId(), type);
            } else {
                log.error("Order event {} for order {} could not be stored: {}", type, event.orderId(),
                        e.getMostSpecificCause().getMessage());
            }
        } catch (ApiException e) {
            log.warn("Order event {} for order {} not applied: {}", type, event.orderId(), e.getMessage());
        }
    }

    @KafkaListener(topics = "${kafka.topic.procurement}")
    public void onProcurementEvent(ProcurementEvent event) {
        if (event == null || event.purchaseOrderId() == null) {
            log.warn("Ignoring procurement event without purchaseOrderId: {}", event);
            return;
        }
        if (!"PO_RECEIVED".equals(event.type())) {
            log.debug("Procurement event {} for PO {} needs no billing action", event.type(), event.purchaseOrderId());
            return;
        }
        try {
            createInvoiceForReceivedPurchaseOrder(event);
        } catch (DataIntegrityViolationException e) {
            // The database refused the insert. If the PO has an invoice now, somebody else created it first.
            if (invoiceService.hasPurchaseInvoiceForPurchaseOrder(event.purchaseOrderId())) {
                log.info("Invoice for PO {} already exists (concurrent create); event ignored",
                        event.purchaseOrderId());
            } else {
                log.error("PO_RECEIVED for PO {} could not be stored: {}", event.purchaseOrderId(),
                        e.getMostSpecificCause().getMessage());
            }
        } catch (ApiException e) {
            log.warn("PO_RECEIVED for PO {} not applied: {}", event.purchaseOrderId(), e.getMessage());
        }
    }

    // ---------------------------------------------------------------- order events

    /** CONFIRMED: creates the SALES invoice with the customer and total that order-service has for the order. */
    private void createInvoiceForConfirmedOrder(OrderEvent event) {
        Long orderId = event.orderId();
        if (invoiceService.hasSalesInvoiceForOrder(orderId)) {
            log.info("Order {} already invoiced; CONFIRMED event ignored", orderId);
            return;
        }
        OrderDto order = fetchOrder(event);
        if (order == null) {
            return;
        }
        if (!eventMatchesOrder(event, order, order.isConfirmedOrLater())) {
            return;
        }
        invoiceService.createSalesInvoiceForOrder(orderId, order.customerid(), order.totalAmount());
    }

    /** CANCELLED: cancels the unpaid SALES invoice of the order, if order-service also has it as CANCELLED. */
    private void cancelInvoicesOfCancelledOrder(OrderEvent event) {
        Long orderId = event.orderId();
        if (!invoiceService.hasOpenSalesInvoiceForOrder(orderId)) {
            log.debug("Order {} has no open SALES invoice; CANCELLED event needs no billing action", orderId);
            return;
        }
        OrderDto order = fetchOrder(event);
        if (order == null) {
            return;
        }
        if (!eventMatchesOrder(event, order, order.isCancelled())) {
            return;
        }
        invoiceService.cancelSalesInvoicesForCancelledOrder(orderId);
    }

    /** Reads the order from order-service. Returns null (after a WARN) when order-service does not know it. */
    private OrderDto fetchOrder(OrderEvent event) {
        OrderDto order;
        try {
            order = orderClient.getOrder(event.orderId());
        } catch (FeignException.NotFound e) {
            order = null;
        }
        if (order == null) {
            log.warn("{} event for unknown order {} ignored", event.type(), event.orderId());
        }
        return order;
    }

    /**
     * Compares the event with the order as order-service has it. They match when the order's status fits the
     * event and the event names no other customer or total. Logs a WARN and returns false when they do not.
     */
    private static boolean eventMatchesOrder(OrderEvent event, OrderDto order, boolean statusFits) {
        String eventName = event.type() + " event for order " + event.orderId();
        if (!statusFits) {
            log.warn("{} ignored: order-service reports status {}", eventName, order.status());
            return false;
        }
        List<String> differentFields = new ArrayList<>();
        if (!sameId(event.customerId(), order.customerid())) {
            differentFields.add("customerId");
        }
        if (!sameAmount(event.totalAmount(), order.totalAmount())) {
            differentFields.add("totalAmount");
        }
        return nothingDiffers(eventName, differentFields, "order-service");
    }

    // ---------------------------------------------------------------- procurement events

    /**
     * PO_RECEIVED: creates the PURCHASE invoice with the supplier and total that procurement-service has for
     * the purchase order.
     */
    private void createInvoiceForReceivedPurchaseOrder(ProcurementEvent event) {
        Long purchaseOrderId = event.purchaseOrderId();
        if (invoiceService.hasPurchaseInvoiceForPurchaseOrder(purchaseOrderId)) {
            log.info("Purchase order {} already invoiced; PO_RECEIVED event ignored", purchaseOrderId);
            return;
        }
        PurchaseOrderDto purchaseOrder = fetchPurchaseOrder(event);
        if (purchaseOrder == null) {
            return;
        }
        if (!eventMatchesPurchaseOrder(event, purchaseOrder)) {
            return;
        }
        invoiceService.createPurchaseInvoiceForPurchaseOrder(purchaseOrderId, purchaseOrder.poNumber(),
                purchaseOrder.supplierId(), purchaseOrder.totalAmount());
    }

    /**
     * Reads the purchase order from procurement-service. Returns null (after a WARN) when procurement-service
     * does not know it.
     */
    private PurchaseOrderDto fetchPurchaseOrder(ProcurementEvent event) {
        PurchaseOrderDto purchaseOrder;
        try {
            purchaseOrder = purchaseOrderClient.getPurchaseOrder(event.purchaseOrderId());
        } catch (FeignException.NotFound e) {
            purchaseOrder = null;
        }
        if (purchaseOrder == null) {
            log.warn("{} event for unknown purchase order {} ignored", event.type(), event.purchaseOrderId());
        }
        return purchaseOrder;
    }

    /**
     * Compares the event with the purchase order as procurement-service has it. They match when the purchase
     * order is RECEIVED and the event names no other PO number, supplier or total. Logs a WARN and returns
     * false when they do not.
     */
    private static boolean eventMatchesPurchaseOrder(ProcurementEvent event, PurchaseOrderDto purchaseOrder) {
        String eventName = event.type() + " event for purchase order " + event.purchaseOrderId();
        if (!purchaseOrder.isReceived()) {
            log.warn("{} ignored: procurement-service reports status {}", eventName, purchaseOrder.status());
            return false;
        }
        List<String> differentFields = new ArrayList<>();
        if (!sameId(event.poNumber(), purchaseOrder.poNumber())) {
            differentFields.add("poNumber");
        }
        if (!sameId(event.supplierId(), purchaseOrder.supplierId())) {
            differentFields.add("supplierId");
        }
        if (!sameAmount(event.totalAmount(), purchaseOrder.totalAmount())) {
            differentFields.add("totalAmount");
        }
        return nothingDiffers(eventName, differentFields, "procurement-service");
    }

    // ---------------------------------------------------------------- comparing an event with the owner's record

    /** True when the list is empty. Otherwise logs which fields of the event differ and returns false. */
    private static boolean nothingDiffers(String eventName, List<String> differentFields, String owner) {
        if (differentFields.isEmpty()) {
            return true;
        }
        log.warn("{} ignored: it disagrees with {}'s record on {}", eventName, owner,
                String.join(", ", differentFields));
        return false;
    }

    /**
     * Compares a party id or PO number of the event with the owner's value, ignoring upper/lower case (as MySQL
     * does) and spaces around them. An event that gives no value matches: the owner's value is used anyway.
     */
    private static boolean sameId(String stated, String actual) {
        if (stated == null || stated.isBlank()) {
            return true;
        }
        if (actual == null) {
            return false;
        }
        return stated.trim().equalsIgnoreCase(actual.trim());
    }

    /** Compares two amounts by value (25.0 equals 25.00). An event that gives no amount matches. */
    private static boolean sameAmount(BigDecimal stated, BigDecimal actual) {
        if (stated == null) {
            return true;
        }
        if (actual == null) {
            return false;
        }
        return stated.compareTo(actual) == 0;
    }
}
