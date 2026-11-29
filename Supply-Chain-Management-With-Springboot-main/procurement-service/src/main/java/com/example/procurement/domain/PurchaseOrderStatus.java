package com.example.procurement.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * The status of a purchase order. Allowed moves:
 * <pre>
 * DRAFT -> PENDING_APPROVAL -> APPROVED -> SENT -> PARTIALLY_RECEIVED -> RECEIVED
 * CANCELLED from DRAFT, PENDING_APPROVAL, APPROVED or SENT (that is, before anything was received)
 * </pre>
 */
public enum PurchaseOrderStatus {
    DRAFT,
    PENDING_APPROVAL,
    APPROVED,
    SENT,
    PARTIALLY_RECEIVED,
    RECEIVED,
    CANCELLED;

    /** The two final statuses. A PO in any other status is "open": goods are still expected. */
    public static final Set<PurchaseOrderStatus> CLOSED = EnumSet.of(RECEIVED, CANCELLED);

    /**
     * The statuses that count for the "open value" of the summary: the order is approved but not completely
     * received. The open value is the part of their lines that was not received yet,
     * (quantity - receivedQuantity) * unitCost.
     */
    public static final Set<PurchaseOrderStatus> OPEN_VALUE = EnumSet.of(APPROVED, SENT, PARTIALLY_RECEIVED);

    /** True when a PO may move from this status to {@code target}. */
    public boolean canTransitionTo(PurchaseOrderStatus target) {
        return switch (this) {
            case DRAFT -> target == PENDING_APPROVAL || target == CANCELLED;
            case PENDING_APPROVAL -> target == APPROVED || target == CANCELLED;
            case APPROVED -> target == SENT || target == CANCELLED;
            case SENT -> target == PARTIALLY_RECEIVED || target == RECEIVED || target == CANCELLED;
            case PARTIALLY_RECEIVED -> target == PARTIALLY_RECEIVED || target == RECEIVED;
            case RECEIVED, CANCELLED -> false;
        };
    }

    /** Goods can be received only after the PO was sent to the supplier. */
    public boolean isReceivable() {
        return this == SENT || this == PARTIALLY_RECEIVED;
    }

    /** True while the PO is neither RECEIVED nor CANCELLED. */
    public boolean isOpen() {
        return !CLOSED.contains(this);
    }
}
