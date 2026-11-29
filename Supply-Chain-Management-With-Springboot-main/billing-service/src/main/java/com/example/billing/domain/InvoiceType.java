package com.example.billing.domain;

/** The two kinds of invoice. */
public enum InvoiceType {
    /** Customer invoice for a sales order. */
    SALES,
    /** Supplier invoice for a received purchase order. */
    PURCHASE
}
