package com.example.billing.domain;

/**
 * The status of an invoice. Allowed moves:
 * <pre>
 * ISSUED -> PARTIALLY_PAID -> PAID
 * ISSUED or PARTIALLY_PAID -> OVERDUE   once the due date has passed; it stays OVERDUE until it is fully PAID
 * ISSUED or OVERDUE -> CANCELLED        only while no payment exists
 * </pre>
 */
public enum InvoiceStatus {
    ISSUED, PARTIALLY_PAID, PAID, OVERDUE, CANCELLED;

    /** A PAID or CANCELLED invoice takes no more payments. */
    public boolean acceptsPayments() {
        return this == ISSUED || this == PARTIALLY_PAID || this == OVERDUE;
    }

    /** A PAID or CANCELLED invoice never becomes overdue, and an OVERDUE one already is. */
    public boolean canBecomeOverdue() {
        return this == ISSUED || this == PARTIALLY_PAID;
    }
}
