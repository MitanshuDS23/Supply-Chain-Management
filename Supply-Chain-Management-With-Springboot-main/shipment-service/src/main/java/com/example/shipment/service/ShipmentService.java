package com.example.shipment.service;

import com.example.common.events.EventPublisher;
import com.example.common.security.SecurityUtils;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderDto;
import com.example.shipment.domain.Shipment;
import com.example.shipment.domain.ShipmentStatus;
import com.example.shipment.dto.AssignShipmentRequest;
import com.example.shipment.dto.CreateShipmentRequest;
import com.example.shipment.dto.ShipmentResponse;
import com.example.shipment.dto.UpdateShipmentStatusRequest;
import com.example.shipment.events.ShipmentEvent;
import com.example.shipment.repository.ShipmentRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Business logic for shipments: create, read, assign to a delivery agent, change the status and cancel.
 * It is used by the REST controller and by the listener for order events.
 */
@Service
@Slf4j
public class ShipmentService {

    private static final int TRACKING_NUMBER_ATTEMPTS = 10;
    /** Size of the destination_address column. A longer address taken from an order is cut to fit. */
    private static final int MAX_ADDRESS_LENGTH = 500;
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));
    /** The same limit as the @Max(100) on the size parameter of the list endpoints. */
    static final int MAX_PAGE_SIZE = 100;

    private final ShipmentRepository repository;
    private final TrackingNumberGenerator trackingNumbers;
    private final EventPublisher eventPublisher;
    private final OrderGateway orders;
    private final Clock clock;
    private final String shipmentTopic;

    public ShipmentService(ShipmentRepository repository, TrackingNumberGenerator trackingNumbers,
            EventPublisher eventPublisher, OrderGateway orders, Clock clock,
            @Value("${kafka.topic.shipment:shipment-events}") String shipmentTopic) {
        this.repository = repository;
        this.trackingNumbers = trackingNumbers;
        this.eventPublisher = eventPublisher;
        this.orders = orders;
        this.clock = clock;
        this.shipmentTopic = shipmentTopic;
    }

    // ---------------------------------------------------------------- create

    /**
     * Creates a shipment by hand (dispatchers only). The order must be CONFIRMED, or SHIPPED without an active
     * shipment. The second case repairs an order that was shipped while its shipment was not dispatched (for
     * example because the shipment was cancelled afterwards).
     *
     * <p>The checks run in this order: the order already has an active shipment (409); order-service does not
     * know the order (400); the order is neither CONFIRMED nor SHIPPED (409); the request names another customer
     * or address than the order (400). Customer and address are always taken from the order.
     */
    @Transactional
    public ShipmentResponse create(CreateShipmentRequest request) {
        ShipmentAccess.requireDispatcher("create shipments");
        Long orderId = request.orderId();
        if (repository.existsByActiveOrderId(orderId)) {
            throw new ConflictException("Order " + orderId + " already has an active shipment");
        }
        OrderDto order = orders.requireOrder(orderId);
        boolean orderCanGetShipment = order.isConfirmed() || order.isShipped();
        if (!orderCanGetShipment) {
            throw new ConflictException("Order " + orderId + " is " + order.status()
                    + "; shipments can only be created for CONFIRMED orders, or SHIPPED orders without an active"
                    + " shipment");
        }
        String customerId = clean(order.customerid());
        String address = clean(order.shippingAddress());
        checkRequestMatchesOrder(request, customerId, address);

        Shipment shipment = newPendingShipment(orderId, "Shipment created by " + SecurityUtils.currentUsername());
        shipment.setCustomerId(customerId);
        shipment.setCarrier(clean(request.carrier()));
        shipment.setOriginWarehouseCode(clean(request.originWarehouseCode()));
        shipment.setDestinationAddress(truncate(address, MAX_ADDRESS_LENGTH));
        shipment.setEstimatedDeliveryDate(request.estimatedDeliveryDate());
        // saveAndFlush writes the row now: if another request creates a shipment for the same order at the same
        // moment, the unique active-order constraint fails inside this call and the caller gets a 409.
        Shipment saved = repository.saveAndFlush(shipment);
        publish("CREATED", saved);
        log.info("Created shipment {} for {} order {}", saved.getTrackingNumber(), order.normalizedStatus(),
                saved.getOrderId());
        return ShipmentResponse.from(saved);
    }

    /** A customerId or destinationAddress in the request must be the same as the order's; otherwise 400. */
    private static void checkRequestMatchesOrder(CreateShipmentRequest request, String orderCustomerId,
            String orderAddress) {
        Long orderId = request.orderId();
        String requestedCustomer = clean(request.customerId());
        // customer ids are usernames, so upper/lower case does not matter
        boolean otherCustomer = requestedCustomer != null && !requestedCustomer.equalsIgnoreCase(orderCustomerId);
        if (otherCustomer) {
            throw new BadRequestException("customerId does not match the customer of order " + orderId
                    + "; leave it out to use the order's customer");
        }
        String requestedAddress = clean(request.destinationAddress());
        boolean otherAddress = requestedAddress != null && !requestedAddress.equals(orderAddress);
        if (otherAddress) {
            throw new BadRequestException("destinationAddress does not match the shipping address of order "
                    + orderId + "; leave it out to use the order's address");
        }
    }

    /**
     * Called for a CONFIRMED order event, after the listener has read the order back from order-service.
     * Creates a PENDING shipment with the customer and address of that order. If the order already has a
     * shipment (in any status) nothing happens, so an event that arrives twice never brings back a shipment
     * that was cancelled on purpose.
     */
    @Transactional
    public Optional<ShipmentResponse> createForConfirmedOrder(Long orderId, String customerId, String shippingAddress) {
        if (repository.existsByOrderId(orderId)) {
            log.info("Order {} already has a shipment; CONFIRMED event ignored", orderId);
            return Optional.empty();
        }
        Shipment shipment = newPendingShipment(orderId,
                "Shipment created automatically for confirmed order " + orderId);
        shipment.setCustomerId(clean(customerId));
        shipment.setDestinationAddress(truncate(clean(shippingAddress), MAX_ADDRESS_LENGTH));
        Shipment saved = repository.saveAndFlush(shipment);
        publish("CREATED", saved);
        log.info("Auto-created shipment {} for confirmed order {}", saved.getTrackingNumber(), orderId);
        return Optional.of(ShipmentResponse.from(saved));
    }

    // ---------------------------------------------------------------- read

    /** True when the order has a shipment in any status, also a cancelled one. */
    @Transactional(readOnly = true)
    public boolean hasShipmentForOrder(Long orderId) {
        return repository.existsByOrderId(orderId);
    }

    /** True when the order has a shipment that is not cancelled. */
    @Transactional(readOnly = true)
    public boolean hasActiveShipmentForOrder(Long orderId) {
        return repository.existsByActiveOrderId(orderId);
    }

    /** Dispatchers get every shipment, a delivery agent only the shipments assigned to them. Newest first. */
    @Transactional(readOnly = true)
    public Page<ShipmentResponse> list(ShipmentStatus status, int page, int size) {
        String agentFilter = null;
        if (!ShipmentAccess.isDispatcher()) {
            agentFilter = SecurityUtils.currentUsername();
        }
        Pageable pageable = Paging.of(page, size, NEWEST_FIRST, MAX_PAGE_SIZE);
        return repository.search(status, agentFilter, pageable).map(ShipmentResponse::from);
    }

    /** The caller's own shipments as a customer (customerId == username), newest first. */
    @Transactional(readOnly = true)
    public Page<ShipmentResponse> listMine(ShipmentStatus status, int page, int size) {
        String customerId = SecurityUtils.currentUsername();
        Pageable pageable = Paging.of(page, size, NEWEST_FIRST, MAX_PAGE_SIZE);
        return repository.findOwn(customerId, status, pageable).map(ShipmentResponse::from);
    }

    /**
     * Reads one shipment. Dispatchers may read every shipment, delivery agents the ones assigned to them and
     * customers their own; anyone else gets a 403.
     */
    @Transactional(readOnly = true)
    public ShipmentResponse get(Long id) {
        Shipment shipment = findShipment(id);
        ShipmentAccess.requireView(shipment);
        return ShipmentResponse.from(shipment);
    }

    /** The order's active shipment, or its most recent (cancelled) one when it has no active shipment. */
    @Transactional(readOnly = true)
    public ShipmentResponse getByOrder(Long orderId) {
        Optional<Shipment> found = repository.findByActiveOrderId(orderId);
        if (found.isEmpty()) {
            found = repository.findFirstByOrderIdOrderByCreatedAtDescIdDesc(orderId);
        }
        Shipment shipment = found
                .orElseThrow(() -> new ResourceNotFoundException("No shipment found for order " + orderId));
        ShipmentAccess.requireView(shipment);
        return ShipmentResponse.from(shipment);
    }

    /** Finds a shipment by its tracking number. The same callers may see it as in {@link #get}; others get a 403. */
    @Transactional(readOnly = true)
    public ShipmentResponse track(String trackingNumber) {
        String normalized = trackingNumber == null ? "" : trackingNumber.trim().toUpperCase(Locale.ROOT);
        Shipment shipment = repository.findByTrackingNumber(normalized)
                .orElseThrow(() -> new ResourceNotFoundException("Shipment with tracking number " + normalized
                        + " not found"));
        ShipmentAccess.requireTrack(shipment);
        return ShipmentResponse.from(shipment);
    }

    // ---------------------------------------------------------------- state changes

    /**
     * Gives the shipment to a delivery agent (dispatchers only). A PENDING or FAILED shipment becomes ASSIGNED.
     * A shipment that is already ASSIGNED can get another agent or another carrier and stays ASSIGNED.
     * Any other status is a 409.
     */
    @Transactional
    public ShipmentResponse assign(Long id, AssignShipmentRequest request) {
        ShipmentAccess.requireDispatcher("assign shipments");
        Shipment shipment = findShipmentForUpdate(id);
        String agent = request.deliveryAgentId().trim();
        String carrier = clean(request.carrier());
        String user = SecurityUtils.currentUsername();
        LocalDateTime now = now();

        if (shipment.getStatus() == ShipmentStatus.ASSIGNED) {
            boolean changed = changeAgentOrCarrier(shipment, agent, carrier, user, now);
            if (!changed) {
                return ShipmentResponse.from(shipment); // nothing changes: no event either
            }
        } else if (shipment.getStatus().canTransitionTo(ShipmentStatus.ASSIGNED)) {
            shipment.setDeliveryAgentId(agent);
            if (carrier != null) {
                shipment.setCarrier(carrier);
            }
            shipment.transitionTo(ShipmentStatus.ASSIGNED, null, "Assigned to delivery agent " + agent, user, now);
        } else {
            throw new ConflictException("Shipment " + shipment.getTrackingNumber() + " is " + shipment.getStatus()
                    + " and cannot be assigned");
        }
        publish(ShipmentStatus.ASSIGNED.name(), shipment);
        log.info("Shipment {} assigned to {} by {}", shipment.getTrackingNumber(), agent, user);
        return ShipmentResponse.from(shipment);
    }

    /**
     * For a shipment that is already ASSIGNED: sets the new agent and/or carrier and adds a tracking entry.
     * Returns false when the request changes nothing.
     */
    private static boolean changeAgentOrCarrier(Shipment shipment, String agent, String carrier, String user,
            LocalDateTime now) {
        // Agent ids are usernames: "Delivery" and "delivery" are the same agent, and the stored id is kept.
        boolean sameAgent = shipment.isAssignedTo(agent);
        boolean sameCarrier = carrier == null || carrier.equals(shipment.getCarrier());
        if (sameAgent && sameCarrier) {
            return false;
        }
        String description;
        if (sameAgent) {
            description = "Carrier changed to " + carrier;
        } else {
            description = "Reassigned from " + shipment.getDeliveryAgentId() + " to " + agent;
            shipment.setDeliveryAgentId(agent);
        }
        if (carrier != null) {
            shipment.setCarrier(carrier);
        }
        shipment.setUpdatedAt(now);
        shipment.addTrackingEvent(ShipmentStatus.ASSIGNED, null, description, user, now);
        return true;
    }

    /**
     * Changes the status. Allowed for a dispatcher and for the delivery agent the shipment is assigned to.
     *
     * <p>DISPATCHED is special: order-service must first move the order to SHIPPED, and only then does the
     * shipment become DISPATCHED. So a cancelled order can never be dispatched, and a dispatch and a cancellation
     * of the same order cannot both succeed. If the order cannot be shipped the caller gets a 409, if
     * order-service cannot confirm that it shipped the order a 503 (try again). The shipment stays unchanged in
     * both cases. Details: {@link OrderGateway#shipOrder}.
     */
    @Transactional
    public ShipmentResponse updateStatus(Long id, UpdateShipmentStatusRequest request) {
        Shipment shipment = findShipmentForUpdate(id);
        ShipmentAccess.requireOperate(shipment);
        ShipmentStatus target = request.status();
        // Check the move first, so a move that is not allowed never reaches order-service.
        shipment.requireTransition(target);
        if (target == ShipmentStatus.DISPATCHED) {
            orders.shipOrder(shipment.getOrderId(), shipment.getDeliveryAgentId());
        }
        String location = clean(request.location());
        String description = clean(request.description());
        if (description == null) {
            description = defaultDescription(target);
        }
        String user = SecurityUtils.currentUsername();
        shipment.transitionTo(target, location, description, user, now());
        publish(target.name(), shipment);
        log.info("Shipment {} -> {} by {}", shipment.getTrackingNumber(), target, user);
        return ShipmentResponse.from(shipment);
    }

    /**
     * Cancels a shipment by hand (dispatchers only). Allowed while the shipment is PENDING or ASSIGNED, was never
     * dispatched, and its order is not SHIPPED or DELIVERED in order-service; otherwise 409. A SHIPPED order can
     * no longer be cancelled, so its shipment must be dispatched instead: cancelling it would leave the order
     * without a shipment. If order-service cannot be asked: 503. A refused cancel leaves the shipment unchanged.
     * A cancelled order (order event) does not go through these checks, see {@link #cancelForCancelledOrder}.
     */
    @Transactional
    public ShipmentResponse cancel(Long id) {
        ShipmentAccess.requireDispatcher("cancel shipments");
        Shipment shipment = findShipmentForUpdate(id);
        requireCancellable(shipment);
        requireOrderNotShipped(shipment);
        String user = SecurityUtils.currentUsername();
        shipment.transitionTo(ShipmentStatus.CANCELLED, null, "Cancelled by " + user, user, now());
        publish(ShipmentStatus.CANCELLED.name(), shipment);
        log.info("Shipment {} cancelled by {}", shipment.getTrackingNumber(), user);
        return ShipmentResponse.from(shipment);
    }

    /**
     * Called for a CANCELLED order event, after the listener has checked with order-service that the order really
     * is CANCELLED. Cancels the order's active shipment if it has not been dispatched yet.
     *
     * <p>A dispatched shipment should be impossible here (dispatching ships the order first, and a SHIPPED order
     * cannot be cancelled). If it happens anyway, the goods are on the road for a cancelled order and a person
     * has to look at it: it is logged as an ERROR and the shipment is left alone.
     */
    @Transactional
    public Optional<ShipmentResponse> cancelForCancelledOrder(Long orderId) {
        Optional<Shipment> active = repository.findActiveByOrderIdForUpdate(orderId);
        if (active.isEmpty()) {
            log.debug("Order {} cancelled; no active shipment to cancel", orderId);
            return Optional.empty();
        }
        Shipment shipment = active.get();
        boolean canBeCancelled = shipment.getStatus().canTransitionTo(ShipmentStatus.CANCELLED);
        if (!canBeCancelled) {
            log.error("Order {} was cancelled but shipment {} is already {}; shipment left unchanged, the goods"
                    + " must be recovered manually", orderId, shipment.getTrackingNumber(), shipment.getStatus());
            return Optional.empty();
        }
        shipment.transitionTo(ShipmentStatus.CANCELLED, null, "Order " + orderId + " was cancelled",
                SecurityUtils.currentUsername(), now());
        publish(ShipmentStatus.CANCELLED.name(), shipment);
        log.info("Shipment {} cancelled because order {} was cancelled", shipment.getTrackingNumber(), orderId);
        return Optional.of(ShipmentResponse.from(shipment));
    }

    // ---------------------------------------------------------------- helpers

    /** A new PENDING shipment with a fresh tracking number, recorded for the current user (or "system"). */
    private Shipment newPendingShipment(Long orderId, String description) {
        String trackingNumber = uniqueTrackingNumber();
        return Shipment.pending(trackingNumber, orderId, SecurityUtils.currentUsername(), description, now());
    }

    /** Generates tracking numbers until one is free; gives up after TRACKING_NUMBER_ATTEMPTS tries. */
    private String uniqueTrackingNumber() {
        for (int attempt = 0; attempt < TRACKING_NUMBER_ATTEMPTS; attempt++) {
            String candidate = trackingNumbers.next();
            if (!repository.existsByTrackingNumber(candidate)) {
                return candidate;
            }
        }
        throw new IllegalStateException("Could not generate a unique tracking number");
    }

    /**
     * 409 unless the shipment is PENDING or ASSIGNED and was never dispatched. A shipment that went
     * DISPATCHED -> FAILED -> ASSIGNED has a cancellable status again, but that dispatch already shipped its order.
     */
    private static void requireCancellable(Shipment shipment) {
        if (!shipment.getStatus().canTransitionTo(ShipmentStatus.CANCELLED)) {
            throw new ConflictException("Shipment " + shipment.getTrackingNumber()
                    + " can only be cancelled before it is dispatched (current status: " + shipment.getStatus() + ")");
        }
        if (shipment.getDispatchedAt() != null) {
            throw new ConflictException("Shipment " + shipment.getTrackingNumber()
                    + " was dispatched before and can no longer be cancelled; dispatch it again instead");
        }
    }

    /**
     * 409 if order-service says the shipment's order is SHIPPED or DELIVERED, 503 if it cannot answer.
     * An order that order-service does not know (it was deleted) does not block the cancel.
     */
    private void requireOrderNotShipped(Shipment shipment) {
        Long orderId = shipment.getOrderId();
        Optional<OrderDto> found;
        try {
            found = orders.findOrder(orderId);
        } catch (ServiceUnavailableException e) {
            throw new ServiceUnavailableException("order-service is unavailable; could not check order " + orderId
                    + ", so shipment " + shipment.getTrackingNumber() + " was not cancelled. Please retry");
        }
        if (found.isEmpty()) {
            log.warn("Order {} of shipment {} is unknown to order-service; the shipment can be cancelled", orderId,
                    shipment.getTrackingNumber());
            return;
        }
        OrderDto order = found.get();
        if (order.isShippedOrDelivered()) {
            throw new ConflictException("Order " + orderId + " is " + order.normalizedStatus()
                    + "; dispatch this shipment instead of cancelling it");
        }
    }

    private Shipment findShipment(Long id) {
        return repository.findById(id).orElseThrow(() -> notFound(id));
    }

    /**
     * Loads the shipment and locks its row until the transaction ends, so two changes of the same shipment
     * (two REST calls, or a REST call and an order event) run one after the other.
     */
    private Shipment findShipmentForUpdate(Long id) {
        return repository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Shipment " + id + " not found");
    }

    /** Publishes a shipment event (key: the order id). It is sent only after the transaction has committed. */
    private void publish(String eventType, Shipment shipment) {
        ShipmentEvent event = ShipmentEvent.of(eventType, shipment, Instant.now(clock));
        eventPublisher.publish(shipmentTopic, shipment.getOrderId(), event);
    }

    /** The current time, cut to microseconds: MySQL stores DATETIME(6), so responses match what is read back later. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /** Removes spaces around the text. Returns null when the text is null or blank. */
    private static String clean(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    /** Cuts the text to at most {@code maxLength} characters. */
    private static String truncate(String value, int maxLength) {
        if (value == null || value.length() <= maxLength) {
            return value;
        }
        return value.substring(0, maxLength);
    }

    /** The text of the tracking entry when the request gives no description. */
    private static String defaultDescription(ShipmentStatus status) {
        return switch (Objects.requireNonNull(status)) {
            case PENDING -> "Shipment created";
            case ASSIGNED -> "Assigned to delivery agent";
            case DISPATCHED -> "Shipment dispatched";
            case IN_TRANSIT -> "Shipment in transit";
            case OUT_FOR_DELIVERY -> "Out for delivery";
            case DELIVERED -> "Shipment delivered";
            case FAILED -> "Delivery attempt failed";
            case CANCELLED -> "Shipment cancelled";
        };
    }
}
