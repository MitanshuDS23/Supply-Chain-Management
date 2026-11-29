package com.example.procurement.events;

import com.example.procurement.domain.PurchaseOrderStatus;

/** What happened to a purchase order. Sent as {@code eventType} of a procurement event. */
public enum ProcurementEventType {
    PO_CREATED,
    PO_SUBMITTED,
    PO_APPROVED,
    PO_SENT,
    PO_PARTIALLY_RECEIVED,
    PO_RECEIVED,
    PO_CANCELLED;

    /** The event type that says a PO has reached {@code status}. */
    public static ProcurementEventType forStatus(PurchaseOrderStatus status) {
        return switch (status) {
            case DRAFT -> PO_CREATED;
            case PENDING_APPROVAL -> PO_SUBMITTED;
            case APPROVED -> PO_APPROVED;
            case SENT -> PO_SENT;
            case PARTIALLY_RECEIVED -> PO_PARTIALLY_RECEIVED;
            case RECEIVED -> PO_RECEIVED;
            case CANCELLED -> PO_CANCELLED;
        };
    }
}
