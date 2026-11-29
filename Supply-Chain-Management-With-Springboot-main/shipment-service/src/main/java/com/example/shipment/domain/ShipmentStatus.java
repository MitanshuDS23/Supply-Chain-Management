package com.example.shipment.domain;

import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * The status of a shipment. Allowed moves:
 * <pre>
 * PENDING -> ASSIGNED -> DISPATCHED -> IN_TRANSIT -> OUT_FOR_DELIVERY -> DELIVERED
 * DISPATCHED | IN_TRANSIT | OUT_FOR_DELIVERY -> FAILED      FAILED -> ASSIGNED (retry)
 * PENDING | ASSIGNED -> CANCELLED (only before DISPATCHED)
 * </pre>
 * Every other move is rejected. A shipment that is ASSIGNED again after FAILED was dispatched before, so
 * ShipmentService refuses to cancel it (its dispatchedAt is set and its order was shipped).
 */
public enum ShipmentStatus {
    PENDING, ASSIGNED, DISPATCHED, IN_TRANSIT, OUT_FOR_DELIVERY, DELIVERED, FAILED, CANCELLED;

    /** For every status: the statuses a shipment may move to from there. */
    private static final Map<ShipmentStatus, Set<ShipmentStatus>> TRANSITIONS = new EnumMap<>(ShipmentStatus.class);

    static {
        TRANSITIONS.put(PENDING, EnumSet.of(ASSIGNED, CANCELLED));
        TRANSITIONS.put(ASSIGNED, EnumSet.of(DISPATCHED, CANCELLED));
        TRANSITIONS.put(DISPATCHED, EnumSet.of(IN_TRANSIT, FAILED));
        TRANSITIONS.put(IN_TRANSIT, EnumSet.of(OUT_FOR_DELIVERY, FAILED));
        TRANSITIONS.put(OUT_FOR_DELIVERY, EnumSet.of(DELIVERED, FAILED));
        TRANSITIONS.put(FAILED, EnumSet.of(ASSIGNED));
        TRANSITIONS.put(DELIVERED, EnumSet.noneOf(ShipmentStatus.class));
        TRANSITIONS.put(CANCELLED, EnumSet.noneOf(ShipmentStatus.class));
    }

    /** True when a shipment may move from this status to the target status. */
    public boolean canTransitionTo(ShipmentStatus target) {
        return target != null && TRANSITIONS.get(this).contains(target);
    }

    /** The statuses a shipment may move to from this one (read-only). */
    public Set<ShipmentStatus> allowedTransitions() {
        return Collections.unmodifiableSet(TRANSITIONS.get(this));
    }

    /** True for a final status (DELIVERED, CANCELLED): a shipment cannot leave it any more. */
    public boolean isTerminal() {
        return TRANSITIONS.get(this).isEmpty();
    }
}
