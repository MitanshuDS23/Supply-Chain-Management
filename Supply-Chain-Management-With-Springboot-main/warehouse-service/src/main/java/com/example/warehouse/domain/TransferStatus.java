package com.example.warehouse.domain;

import java.util.EnumSet;
import java.util.Set;

/**
 * Stock transfer life cycle:
 * <pre>
 * REQUESTED -> IN_TRANSIT -> COMPLETED
 * REQUESTED | IN_TRANSIT -> CANCELLED
 * </pre>
 */
public enum TransferStatus {
    REQUESTED,
    IN_TRANSIT,
    COMPLETED,
    CANCELLED;

    /** Transfers that still reference their warehouses (block deactivation). */
    public static final Set<TransferStatus> OPEN = EnumSet.of(REQUESTED, IN_TRANSIT);

    public boolean canTransitionTo(TransferStatus target) {
        return switch (this) {
            case REQUESTED -> target == IN_TRANSIT || target == CANCELLED;
            case IN_TRANSIT -> target == COMPLETED || target == CANCELLED;
            case COMPLETED, CANCELLED -> false;
        };
    }
}
