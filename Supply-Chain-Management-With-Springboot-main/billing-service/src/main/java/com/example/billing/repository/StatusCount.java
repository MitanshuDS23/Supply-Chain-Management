package com.example.billing.repository;

import com.example.billing.domain.InvoiceStatus;

/** One result row of InvoiceRepository#countByStatus: how many invoices have the status. */
public interface StatusCount {
    InvoiceStatus getStatus();

    long getTotal();
}
