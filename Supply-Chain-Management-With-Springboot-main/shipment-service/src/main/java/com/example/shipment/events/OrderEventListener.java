package com.example.shipment.events;

import com.example.common.web.ApiException;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderDto;
import com.example.shipment.service.OrderGateway;
import com.example.shipment.service.ShipmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * Listens to the order-events topic. A CONFIRMED order gets a PENDING shipment (only once per order). For a
 * CANCELLED order the shipment is cancelled if it has not been dispatched yet.
 *
 * <p>Kafka has no login, so anyone who can reach it could send a fake event. An event therefore only says which
 * order to look at: before anything changes, the order is read back from order-service (with shipment-service's
 * SERVICE token), and the shipment takes its customer and address from that order, never from the event.
 * <ul>
 * <li>order-service does not know the order (404), or the order's status does not fit the event: a warning is
 * logged and the event is skipped;</li>
 * <li>order-service is unavailable: the 503 is rethrown, so the shared Kafka error handler retries the event;</li>
 * <li>a business rule refuses the change, or the database rejects the data: it is logged and the event is
 * skipped, because trying again would give the same answer. Any other technical error is not caught, so the
 * event is retried.</li>
 * </ul>
 * order-service is only asked when there is something to do: a CONFIRMED event for an order that already has a
 * shipment, or a CANCELLED event for an order without an active shipment, is finished without a remote call.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class OrderEventListener {

    private final ShipmentService shipmentService;
    private final OrderGateway orders;

    @KafkaListener(topics = "${kafka.topic.order}")
    public void on(OrderEvent event) {
        if (event == null || event.orderId() == null) {
            log.warn("Ignoring order event without orderId: {}", event);
            return;
        }
        String type = event.type();
        try {
            switch (type) {
                case "CONFIRMED" -> onConfirmed(event);
                case "CANCELLED" -> onCancelled(event.orderId());
                default -> log.debug("Order event {} for order {} needs no shipment action", type, event.orderId());
            }
        } catch (ServiceUnavailableException e) {
            // order-service could not be asked: rethrown, so the shared Kafka error handler retries the event
            throw e;
        } catch (DataIntegrityViolationException e) {
            if (shipmentService.hasShipmentForOrder(event.orderId())) {
                // unique active-order constraint: another request created the shipment at the same moment
                log.info("Shipment for order {} already exists (concurrent create); event {} ignored",
                        event.orderId(), type);
            } else {
                // a data problem that is the same on every try (e.g. a value that is too long): no retry
                log.error("Order event {} for order {} could not be stored: {}", type, event.orderId(),
                        e.getMostSpecificCause().getMessage());
            }
        } catch (ApiException e) {
            // a business rule refused the change: trying again would give the same answer, so no retry
            log.warn("Order event {} for order {} not applied: {}", type, event.orderId(), e.getMessage());
        }
    }

    /** Creates a PENDING shipment, but only if order-service says the order is CONFIRMED. */
    private void onConfirmed(OrderEvent event) {
        Long orderId = event.orderId();
        if (shipmentService.hasShipmentForOrder(orderId)) {
            log.info("Order {} already has a shipment; CONFIRMED event ignored", orderId);
            return;
        }
        Optional<OrderDto> found = orders.findOrder(orderId);
        if (found.isEmpty()) {
            log.warn("CONFIRMED event for unknown order {} ignored", orderId);
            return;
        }
        OrderDto order = found.get();
        if (!order.isConfirmed()) {
            boolean orderMovedOn = order.isShippedOrDelivered() || order.isCancelled();
            if (orderMovedOn) {
                // the order went further before the event was read: it needs no new shipment any more
                log.info("CONFIRMED event for order {} ignored: the order is already {}", orderId,
                        order.normalizedStatus());
            } else {
                log.warn("CONFIRMED event for order {} ignored: order-service reports the order as {}", orderId,
                        order.status());
            }
            return;
        }
        boolean otherCustomer = differs(event.customerId(), order.customerid(), true);
        boolean otherAddress = differs(event.shippingAddress(), order.shippingAddress(), false);
        if (otherCustomer || otherAddress) {
            log.warn("CONFIRMED event for order {} names another customer or address than the order; the order's"
                    + " values are used", orderId);
        }
        shipmentService.createForConfirmedOrder(orderId, order.customerid(), order.shippingAddress());
    }

    /** Cancels the active shipment, but only if order-service says the order is CANCELLED. */
    private void onCancelled(Long orderId) {
        if (!shipmentService.hasActiveShipmentForOrder(orderId)) {
            log.debug("Order {} cancelled; no active shipment to cancel", orderId);
            return;
        }
        Optional<OrderDto> found = orders.findOrder(orderId);
        if (found.isEmpty()) {
            log.warn("CANCELLED event for unknown order {} ignored (a dispatcher can still cancel its shipment)",
                    orderId);
            return;
        }
        OrderDto order = found.get();
        if (!order.isCancelled()) {
            log.warn("CANCELLED event for order {} ignored: order-service reports the order as {}", orderId,
                    order.status());
            return;
        }
        shipmentService.cancelForCancelledOrder(orderId);
    }

    /**
     * True if the event has a value (not blank) that is not the same as the order's value. Spaces around the
     * values do not count; customer ids are compared with {@code ignoreCase}.
     */
    private static boolean differs(String fromEvent, String fromOrder, boolean ignoreCase) {
        if (fromEvent == null || fromEvent.isBlank()) {
            return false;
        }
        String eventValue = fromEvent.trim();
        String orderValue = fromOrder == null ? "" : fromOrder.trim();
        if (ignoreCase) {
            return !eventValue.equalsIgnoreCase(orderValue);
        }
        return !eventValue.equals(orderValue);
    }
}
