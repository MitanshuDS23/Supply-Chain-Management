package com.example.billing.domain;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * An invoice (table "invoices"). A SALES invoice bills a customer, usually for an order; a PURCHASE invoice is
 * what the company owes a supplier, usually for a received purchase order. The rules for the amounts and the
 * status changes (issue, payment, cancel, overdue) are the methods of this class.
 */
@Entity
@Table(name = "invoices",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_invoice_number", columnNames = "invoice_number"),
                @UniqueConstraint(name = "uk_invoice_source_key", columnNames = "source_key"),
                @UniqueConstraint(name = Invoice.OPEN_KEY_CONSTRAINT, columnNames = "open_key")
        },
        indexes = {
                @Index(name = "idx_invoice_party", columnList = "party_id"),
                @Index(name = "idx_invoice_status_due", columnList = "status,due_date"),
                @Index(name = "idx_invoice_order", columnList = "order_id"),
                @Index(name = "idx_invoice_po", columnList = "purchase_order_id")
        })
@Getter
@Setter
@NoArgsConstructor
public class Invoice {

    /** Unique constraint on {@link #openKey}: one open invoice per order / purchase order and type. */
    public static final String OPEN_KEY_CONSTRAINT = "uk_invoice_open_key";
    /** {@link #openKey} = type + infix + id, for example "SALES:ORDER:7" or "PURCHASE:PO:3". */
    public static final String ORDER_KEY_INFIX = ":ORDER:";
    public static final String PO_KEY_INFIX = ":PO:";

    private static final DateTimeFormatter NUMBER_DATE = DateTimeFormatter.BASIC_ISO_DATE;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** INV-yyyyMMdd-NNNNN. It contains the id, so it is set right after the first insert. */
    @Column(name = "invoice_number", length = 32)
    private String invoiceNumber;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InvoiceType type;

    @Column(name = "order_id")
    private Long orderId;

    @Column(name = "purchase_order_id")
    private Long purchaseOrderId;

    /** Who the invoice is for: the customer's username (SALES) or the supplier id (PURCHASE). */
    @Column(name = "party_id", nullable = false, length = 100)
    private String partyId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InvoiceStatus status;

    @Column(nullable = false, precision = 15, scale = 2)
    private BigDecimal subtotal;

    @Column(name = "tax_rate", nullable = false, precision = 7, scale = 4)
    private BigDecimal taxRate;

    @Column(name = "tax_amount", nullable = false, precision = 15, scale = 2)
    private BigDecimal taxAmount;

    @Column(name = "total_amount", nullable = false, precision = 15, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "amount_paid", nullable = false, precision = 15, scale = 2)
    private BigDecimal amountPaid;

    @Column(name = "balance_due", nullable = false, precision = 15, scale = 2)
    private BigDecimal balanceDue;

    @Column(name = "issue_date", nullable = false)
    private LocalDate issueDate;

    @Column(name = "due_date", nullable = false)
    private LocalDate dueDate;

    @Column(length = 1000)
    private String notes;

    /**
     * Set only on invoices created automatically from an event ("ORDER:7", "PO:3"); null on manual ones.
     * The column is unique, so the same event delivered twice can never create a second invoice.
     */
    @Column(name = "source_key", length = 64)
    private String sourceKey;

    /**
     * "SALES:ORDER:7" or "PURCHASE:PO:3" while the invoice is not cancelled. Null once it is cancelled, and
     * for an invoice without an order or purchase order. The column is unique, so the database itself allows
     * only one open invoice per order / purchase order and type, for manual and automatic invoices, even
     * when two requests arrive at the same time (several nulls are allowed). It has no setter: only
     * {@link #reserveOpenKey()} and {@link #cancel} change it.
     */
    @Column(name = "open_key", length = 64)
    @Setter(AccessLevel.NONE)
    private String openKey;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /**
     * Creates a new ISSUED invoice. The subtotal is rounded to 2 decimals, tax = subtotal x tax rate (rounded
     * half up), total = subtotal + tax, and the whole total is still due.
     */
    public static Invoice issue(InvoiceType type, String partyId, BigDecimal subtotal, BigDecimal taxRate,
            LocalDate issueDate, LocalDate dueDate, LocalDateTime now) {
        BigDecimal roundedSubtotal = Money.of(subtotal);
        if (roundedSubtotal.signum() <= 0) {
            throw new BadRequestException("subtotal must be greater than 0");
        }
        boolean taxRateOutOfRange = taxRate == null || taxRate.signum() < 0 || taxRate.compareTo(BigDecimal.ONE) > 0;
        if (taxRateOutOfRange) {
            throw new BadRequestException("taxRate must be between 0 and 1");
        }
        if (dueDate.isBefore(issueDate)) {
            throw new BadRequestException("dueDate cannot be before the issue date " + issueDate);
        }
        Invoice invoice = new Invoice();
        invoice.type = type;
        invoice.partyId = partyId;
        invoice.status = InvoiceStatus.ISSUED;
        invoice.subtotal = roundedSubtotal;
        invoice.taxRate = taxRate;
        invoice.taxAmount = Money.tax(roundedSubtotal, taxRate);
        invoice.totalAmount = Money.of(roundedSubtotal.add(invoice.taxAmount));
        invoice.amountPaid = Money.ZERO;
        invoice.balanceDue = invoice.totalAmount;
        invoice.issueDate = issueDate;
        invoice.dueDate = dueDate;
        invoice.createdAt = now;
        invoice.updatedAt = now;
        return invoice;
    }

    /**
     * Builds the open key of an invoice of the given type for an order ("SALES:ORDER:7") or a purchase order
     * ("PURCHASE:PO:3"). Returns null when both ids are null.
     */
    public static String openKey(InvoiceType type, Long orderId, Long purchaseOrderId) {
        if (orderId != null) {
            return type.name() + ORDER_KEY_INFIX + orderId;
        }
        if (purchaseOrderId != null) {
            return type.name() + PO_KEY_INFIX + purchaseOrderId;
        }
        return null;
    }

    /**
     * Fills {@link #openKey} from the order / purchase order of this invoice. Call it right before the first
     * insert, after orderId / purchaseOrderId are set: the insert then fails on {@link #OPEN_KEY_CONSTRAINT}
     * when another open invoice of the same type already has the same key.
     */
    public void reserveOpenKey() {
        if (status == InvoiceStatus.CANCELLED) {
            openKey = null;
        } else {
            openKey = openKey(type, orderId, purchaseOrderId);
        }
    }

    /** Sets the invoice number. It needs the database id, so call it after the invoice was inserted. */
    public void assignNumber() {
        if (id == null) {
            throw new IllegalStateException("Invoice must be persisted before it gets a number");
        }
        invoiceNumber = "INV-" + issueDate.format(NUMBER_DATE) + "-" + String.format("%05d", id);
    }

    /**
     * Books a payment on this invoice and returns the payment to save. The amount must be greater than 0 and
     * not more than the balance due, and the invoice must not be CANCELLED or PAID. The status becomes PAID
     * when nothing is left to pay, otherwise PARTIALLY_PAID (an OVERDUE invoice stays OVERDUE).
     */
    public Payment applyPayment(BigDecimal amount, PaymentMethod method, String reference, String recordedBy,
            LocalDateTime now) {
        if (!status.acceptsPayments()) {
            throw new ConflictException("Invoice " + invoiceNumber + " is " + status + " and does not accept payments");
        }
        BigDecimal paid = Money.of(amount);
        if (paid.signum() <= 0) {
            throw new BadRequestException("Payment amount must be greater than 0");
        }
        if (paid.compareTo(balanceDue) > 0) {
            throw new ConflictException("Payment of " + paid + " exceeds the balance due of " + balanceDue
                    + " on invoice " + invoiceNumber);
        }
        amountPaid = Money.of(amountPaid.add(paid));
        balanceDue = Money.of(totalAmount.subtract(amountPaid));
        if (balanceDue.signum() == 0) {
            status = InvoiceStatus.PAID;
        } else if (status != InvoiceStatus.OVERDUE) {
            status = InvoiceStatus.PARTIALLY_PAID;
        }
        updatedAt = now;
        return Payment.of(this, paid, method, reference, recordedBy, now);
    }

    /** Cancels the invoice. Only an invoice without payments can be cancelled. */
    public void cancel(LocalDateTime now) {
        if (status == InvoiceStatus.CANCELLED) {
            throw new ConflictException("Invoice " + invoiceNumber + " is already cancelled");
        }
        if (status == InvoiceStatus.PAID || amountPaid.signum() > 0) {
            throw new ConflictException("Invoice " + invoiceNumber + " has payments and cannot be cancelled");
        }
        status = InvoiceStatus.CANCELLED;
        // Without the key the order / purchase order can get a new invoice.
        openKey = null;
        updatedAt = now;
    }

    /**
     * Marks the invoice OVERDUE when it is ISSUED or PARTIALLY_PAID, still has a balance and its due date is
     * before today. Returns true when the status was changed.
     */
    public boolean markOverdueIfPastDue(LocalDate today, LocalDateTime now) {
        if (status.canBecomeOverdue() && balanceDue.signum() > 0 && dueDate.isBefore(today)) {
            status = InvoiceStatus.OVERDUE;
            updatedAt = now;
            return true;
        }
        return false;
    }

    public boolean hasPayments() {
        return amountPaid != null && amountPaid.signum() > 0;
    }
}
