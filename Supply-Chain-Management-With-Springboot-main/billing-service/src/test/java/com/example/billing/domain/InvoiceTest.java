package com.example.billing.domain;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InvoiceTest {

    private static final LocalDate ISSUE = LocalDate.of(2026, 11, 16);
    private static final LocalDateTime NOW = ISSUE.atTime(10, 0);
    private static final BigDecimal RATE = new BigDecimal("0.18");

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    private static Invoice invoice(String subtotal) {
        Invoice i = Invoice.issue(InvoiceType.SALES, "customer", m(subtotal), RATE, ISSUE, ISSUE.plusDays(30), NOW);
        i.setId(4L);
        i.assignNumber();
        return i;
    }

    // ------------------------------------------------------------ amounts

    @Test
    void computesTaxTotalAndBalanceWithTwoDecimals() {
        Invoice i = invoice("25");
        assertThat(i.getSubtotal()).isEqualTo(m("25.00"));
        assertThat(i.getTaxAmount()).isEqualTo(m("4.50"));
        assertThat(i.getTotalAmount()).isEqualTo(m("29.50"));
        assertThat(i.getAmountPaid()).isEqualTo(m("0.00"));
        assertThat(i.getBalanceDue()).isEqualTo(m("29.50"));
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.ISSUED);
    }

    @Test
    void roundsHalfUp() {
        // 33.33 * 0.18 = 5.9994 -> 6.00 ; 19.995 -> 20.00 ; 0.25 * 0.18 = 0.045 -> 0.05
        assertThat(invoice("33.33").getTaxAmount()).isEqualTo(m("6.00"));
        assertThat(invoice("19.995").getSubtotal()).isEqualTo(m("20.00"));
        assertThat(invoice("0.25").getTaxAmount()).isEqualTo(m("0.05"));
        assertThat(invoice("0.25").getTotalAmount()).isEqualTo(m("0.30"));
    }

    @Test
    void zeroTaxRateAndInvalidInputs() {
        Invoice noTax = Invoice.issue(InvoiceType.PURCHASE, "SUP-1", m("100"), BigDecimal.ZERO, ISSUE, ISSUE, NOW);
        assertThat(noTax.getTotalAmount()).isEqualTo(m("100.00"));
        assertThatThrownBy(() -> Invoice.issue(InvoiceType.SALES, "c", m("0.004"), RATE, ISSUE, ISSUE, NOW))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Invoice.issue(InvoiceType.SALES, "c", m("10"), m("1.5"), ISSUE, ISSUE, NOW))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> Invoice.issue(InvoiceType.SALES, "c", m("10"), RATE, ISSUE, ISSUE.minusDays(1), NOW))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void invoiceNumberUsesIssueDateAndFiveDigitId() {
        assertThat(invoice("10").getInvoiceNumber()).isEqualTo("INV-20261116-00004");
    }

    // ------------------------------------------------------------ payments

    @Test
    void partialThenFullPayment() {
        Invoice i = invoice("25"); // 29.50
        Payment p1 = i.applyPayment(m("10"), PaymentMethod.CARD, "r1", "finance", NOW);
        assertThat(p1.getAmount()).isEqualTo(m("10.00"));
        assertThat(p1.getInvoice()).isSameAs(i);
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
        assertThat(i.getAmountPaid()).isEqualTo(m("10.00"));
        assertThat(i.getBalanceDue()).isEqualTo(m("19.50"));

        i.applyPayment(m("19.50"), PaymentMethod.UPI, null, "finance", NOW);
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.PAID);
        assertThat(i.getBalanceDue()).isEqualTo(m("0.00"));
        assertThat(i.getAmountPaid()).isEqualTo(m("29.50"));
    }

    @Test
    void paymentAboveBalanceIsConflictAndChangesNothing() {
        Invoice i = invoice("25");
        assertThatThrownBy(() -> i.applyPayment(m("29.51"), PaymentMethod.CASH, null, "f", NOW))
                .isInstanceOf(ConflictException.class).hasMessageContaining("exceeds");
        assertThat(i.getBalanceDue()).isEqualTo(m("29.50"));
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.ISSUED);
    }

    @Test
    void paymentRoundedToZeroIsBadRequest() {
        Invoice i = invoice("25");
        assertThatThrownBy(() -> i.applyPayment(m("0.004"), PaymentMethod.CASH, null, "f", NOW))
                .isInstanceOf(BadRequestException.class);
    }

    @Test
    void paidAndCancelledInvoicesRejectPayments() {
        Invoice paid = invoice("10");
        paid.applyPayment(paid.getBalanceDue(), PaymentMethod.CARD, null, "f", NOW);
        assertThatThrownBy(() -> paid.applyPayment(m("1"), PaymentMethod.CARD, null, "f", NOW))
                .isInstanceOf(ConflictException.class);

        Invoice cancelled = invoice("10");
        cancelled.cancel(NOW);
        assertThatThrownBy(() -> cancelled.applyPayment(m("1"), PaymentMethod.CARD, null, "f", NOW))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void overdueInvoiceStaysOverdueUntilFullyPaid() {
        Invoice i = invoice("25");
        assertThat(i.markOverdueIfPastDue(ISSUE.plusDays(31), NOW)).isTrue();
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.OVERDUE);

        i.applyPayment(m("5"), PaymentMethod.CARD, null, "f", NOW);
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.OVERDUE);
        assertThat(i.getBalanceDue()).isEqualTo(m("24.50"));

        i.applyPayment(m("24.50"), PaymentMethod.CARD, null, "f", NOW);
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.PAID);
    }

    // ------------------------------------------------------------ overdue & cancel

    @Test
    void overdueOnlyWhenPastDueAndOpen() {
        Invoice i = invoice("25"); // due ISSUE+30
        assertThat(i.markOverdueIfPastDue(ISSUE.plusDays(30), NOW)).isFalse(); // due today is not overdue
        assertThat(i.getStatus()).isEqualTo(InvoiceStatus.ISSUED);

        Invoice partial = invoice("25");
        partial.applyPayment(m("1"), PaymentMethod.CARD, null, "f", NOW);
        assertThat(partial.markOverdueIfPastDue(ISSUE.plusDays(31), NOW)).isTrue();

        Invoice paid = invoice("25");
        paid.applyPayment(paid.getBalanceDue(), PaymentMethod.CARD, null, "f", NOW);
        assertThat(paid.markOverdueIfPastDue(ISSUE.plusDays(31), NOW)).isFalse();
        assertThat(paid.getStatus()).isEqualTo(InvoiceStatus.PAID);

        Invoice cancelled = invoice("25");
        cancelled.cancel(NOW);
        assertThat(cancelled.markOverdueIfPastDue(ISSUE.plusDays(31), NOW)).isFalse();
    }

    // ------------------------------------------------------------ open key (one open invoice per order / PO)

    @Test
    void openKeyNamesTypeAndReferencedOrderOrPurchaseOrder() {
        assertThat(Invoice.openKey(InvoiceType.SALES, 7L, null)).isEqualTo("SALES:ORDER:7");
        assertThat(Invoice.openKey(InvoiceType.PURCHASE, null, 3L)).isEqualTo("PURCHASE:PO:3");
        assertThat(Invoice.openKey(InvoiceType.SALES, null, null)).isNull();
    }

    @Test
    void reservedOpenKeyIsReleasedOnCancel() {
        Invoice i = invoice("25");
        assertThat(i.getOpenKey()).isNull(); // only reserved right before the insert
        i.setOrderId(7L);
        i.reserveOpenKey();
        assertThat(i.getOpenKey()).isEqualTo("SALES:ORDER:7");

        i.applyPayment(m("29.50"), PaymentMethod.CARD, null, "f", NOW);
        assertThat(i.getOpenKey()).as("a PAID invoice still counts as the order's invoice")
                .isEqualTo("SALES:ORDER:7");

        Invoice cancelled = invoice("25");
        cancelled.setOrderId(7L);
        cancelled.reserveOpenKey();
        cancelled.cancel(NOW);
        assertThat(cancelled.getOpenKey()).isNull();
        cancelled.reserveOpenKey();
        assertThat(cancelled.getOpenKey()).isNull();
    }

    @Test
    void cancelOnlyWithoutPayments() {
        Invoice partial = invoice("25");
        partial.applyPayment(m("1"), PaymentMethod.CARD, null, "f", NOW);
        assertThatThrownBy(() -> partial.cancel(NOW)).isInstanceOf(ConflictException.class);

        Invoice overdue = invoice("25");
        overdue.markOverdueIfPastDue(ISSUE.plusDays(31), NOW);
        overdue.cancel(NOW);
        assertThat(overdue.getStatus()).isEqualTo(InvoiceStatus.CANCELLED);
        assertThatThrownBy(() -> overdue.cancel(NOW)).isInstanceOf(ConflictException.class);
    }
}
