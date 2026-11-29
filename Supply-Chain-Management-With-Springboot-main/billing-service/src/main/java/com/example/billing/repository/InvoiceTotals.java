package com.example.billing.repository;

import com.example.billing.domain.InvoiceType;

import java.math.BigDecimal;

/** One result row of InvoiceRepository#totalsByTypeExcluding: the summed amounts of one invoice type. */
public interface InvoiceTotals {
    InvoiceType getType();

    BigDecimal getTotalInvoiced();

    BigDecimal getTotalPaid();

    BigDecimal getTotalOutstanding();
}
