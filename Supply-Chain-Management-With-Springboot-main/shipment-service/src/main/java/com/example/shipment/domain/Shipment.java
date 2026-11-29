package com.example.shipment.domain;

import com.example.common.web.ConflictException;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * A shipment of one order (table "shipments") together with its tracking history.
 * An order can have several shipments over time, but only one of them may be active (not CANCELLED).
 */
@Entity
@Table(name = "shipments",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_shipment_tracking_number", columnNames = "tracking_number"),
                @UniqueConstraint(name = "uk_shipment_active_order", columnNames = "active_order_id")
        },
        indexes = {
                @Index(name = "idx_shipment_order", columnList = "order_id"),
                @Index(name = "idx_shipment_agent", columnList = "delivery_agent_id"),
                @Index(name = "idx_shipment_customer", columnList = "customer_id"),
                @Index(name = "idx_shipment_status", columnList = "status")
        })
@Getter
@Setter
@NoArgsConstructor
public class Shipment {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "tracking_number", nullable = false, length = 32)
    private String trackingNumber;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    /**
     * The same as {@link #orderId} while the shipment is not CANCELLED, and null afterwards. The unique
     * constraint on this column makes the database refuse a second active shipment for the same order.
     */
    @Column(name = "active_order_id")
    private Long activeOrderId;

    @Column(name = "customer_id", length = 100)
    private String customerId;

    @Column(length = 100)
    private String carrier;

    @Column(name = "delivery_agent_id", length = 100)
    private String deliveryAgentId;

    @Column(name = "origin_warehouse_code", length = 50)
    private String originWarehouseCode;

    @Column(name = "destination_address", length = 500)
    private String destinationAddress;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ShipmentStatus status;

    @Column(name = "estimated_delivery_date")
    private LocalDate estimatedDeliveryDate;

    @Column(name = "dispatched_at")
    private LocalDateTime dispatchedAt;

    @Column(name = "delivered_at")
    private LocalDateTime deliveredAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @OneToMany(mappedBy = "shipment", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("timestamp ASC, id ASC")
    @BatchSize(size = 50)
    private List<TrackingEvent> trackingEvents = new ArrayList<>();

    /** Creates a new PENDING shipment with its first tracking entry. */
    public static Shipment pending(String trackingNumber, Long orderId, String recordedBy, String description,
            LocalDateTime now) {
        Shipment shipment = new Shipment();
        shipment.trackingNumber = trackingNumber;
        shipment.orderId = orderId;
        shipment.activeOrderId = orderId;
        shipment.status = ShipmentStatus.PENDING;
        shipment.createdAt = now;
        shipment.updatedAt = now;
        shipment.addTrackingEvent(ShipmentStatus.PENDING, null, description, recordedBy, now);
        return shipment;
    }

    /**
     * Moves the shipment to the {@code target} status, sets dispatchedAt/deliveredAt and adds a tracking entry.
     *
     * @throws ConflictException if the status table does not allow the move
     */
    public void transitionTo(ShipmentStatus target, String location, String description, String recordedBy,
            LocalDateTime now) {
        requireTransition(target);
        status = target;
        if (target == ShipmentStatus.DISPATCHED) {
            dispatchedAt = now;
        } else if (target == ShipmentStatus.DELIVERED) {
            deliveredAt = now;
        } else if (target == ShipmentStatus.CANCELLED) {
            // a cancelled shipment is no longer the order's active shipment
            activeOrderId = null;
        }
        updatedAt = now;
        addTrackingEvent(target, location, description, recordedBy, now);
    }

    /**
     * Checks that {@link #transitionTo} would accept the {@code target} status, without changing anything.
     * A caller can use it to check a move before it asks another service to go along with it.
     *
     * @throws ConflictException if the move is not allowed
     */
    public void requireTransition(ShipmentStatus target) {
        if (!status.canTransitionTo(target)) {
            String reason;
            if (status.isTerminal()) {
                reason = " (" + status + " is final)";
            } else {
                reason = "; allowed: " + status.allowedTransitions();
            }
            throw new ConflictException("Shipment " + trackingNumber + " cannot move from " + status + " to " + target
                    + reason);
        }
        boolean hasNoDeliveryAgent = deliveryAgentId == null || deliveryAgentId.isBlank();
        if (target == ShipmentStatus.ASSIGNED && hasNoDeliveryAgent) {
            throw new ConflictException("Shipment " + trackingNumber + " has no delivery agent; use the assign endpoint");
        }
    }

    /** Adds an entry to the tracking history. It is saved together with the shipment. */
    public TrackingEvent addTrackingEvent(ShipmentStatus eventStatus, String location, String description,
            String recordedBy, LocalDateTime now) {
        TrackingEvent event = new TrackingEvent();
        event.setShipment(this);
        event.setStatus(eventStatus);
        event.setLocation(location);
        event.setDescription(description);
        event.setRecordedBy(recordedBy);
        event.setTimestamp(now);
        trackingEvents.add(event);
        return event;
    }

    /**
     * True when this delivery agent has the shipment. Agent and customer ids are usernames; they are compared
     * ignoring upper/lower case, the way MySQL compares them in the list queries. So a shipment that a user
     * can list is also a shipment they can open.
     */
    public boolean isAssignedTo(String username) {
        return deliveryAgentId != null && deliveryAgentId.equalsIgnoreCase(username);
    }

    /** True when the shipment is for this customer. Ignores upper/lower case, see {@link #isAssignedTo}. */
    public boolean belongsToCustomer(String username) {
        return customerId != null && customerId.equalsIgnoreCase(username);
    }
}
