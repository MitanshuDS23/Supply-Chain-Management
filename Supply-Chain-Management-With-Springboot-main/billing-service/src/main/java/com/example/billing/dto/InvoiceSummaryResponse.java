package com.example.billing.dto;

import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;

import java.math.BigDecimal;
import java.util.Map;

/**
 * Answer of GET /invoices/summary. The three top-level totals are the receivables (SALES invoices: money
 * customers owe the company). {@code receivables} repeats them and {@code payables} has the same totals for
 * PURCHASE invoices (money the company owes suppliers), so the two are never added together. Cancelled
 * invoices are not in the totals. overdueCount and countsByStatus count both types, and countsByStatus has
 * every status (0 when no invoice has it).
 */
public record InvoiceSummaryResponse(BigDecimal totalInvoiced, BigDecimal totalPaid, BigDecimal totalOutstanding,
        long overdueCount, Map<InvoiceStatus, Long> countsByStatus, Totals receivables, Totals payables) {

    public static InvoiceSummaryResponse of(Totals receivables, Totals payables, long overdueCount,
            Map<InvoiceStatus, Long> countsByStatus) {
        return new InvoiceSummaryResponse(receivables.totalInvoiced(), receivables.totalPaid(),
                receivables.totalOutstanding(), overdueCount, countsByStatus, receivables, payables);
    }

    /** The invoiced, paid and outstanding amounts of one invoice type, with 2 decimals. */
    public record Totals(BigDecimal totalInvoiced, BigDecimal totalPaid, BigDecimal totalOutstanding) {

        public static final Totals ZERO = new Totals(Money.ZERO, Money.ZERO, Money.ZERO);

        /** Rounds the sums to 2 decimals. A null sum (no invoices) counts as 0.00. */
        public static Totals of(BigDecimal totalInvoiced, BigDecimal totalPaid, BigDecimal totalOutstanding) {
            return new Totals(Money.of(totalInvoiced), Money.of(totalPaid), Money.of(totalOutstanding));
        }
    }
}
