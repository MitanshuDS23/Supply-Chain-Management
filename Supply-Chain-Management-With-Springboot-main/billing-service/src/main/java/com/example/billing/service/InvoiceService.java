package com.example.billing.service;

import com.example.billing.config.BillingProperties;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.InvoiceType;
import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.dto.CreateInvoiceRequest;
import com.example.billing.dto.InvoiceResponse;
import com.example.billing.dto.InvoiceSummaryResponse;
import com.example.billing.dto.InvoiceSummaryResponse.Totals;
import com.example.billing.dto.PaymentResponse;
import com.example.billing.dto.RecordPaymentRequest;
import com.example.billing.events.BillingEvent;
import com.example.billing.repository.InvoiceRepository;
import com.example.billing.repository.InvoiceTotals;
import com.example.billing.repository.PaymentRepository;
import com.example.billing.repository.StatusCount;
import com.example.common.events.EventPublisher;
import com.example.common.security.SecurityUtils;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import lombok.extern.slf4j.Slf4j;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Business logic for invoices: creating them (by hand, or from an order / purchase order event), the read
 * queries, payments, cancelling and the overdue check.
 */
@Service
@Slf4j
public class InvoiceService {

    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final InvoiceRepository invoiceRepository;
    private final PaymentRepository paymentRepository;
    private final EventPublisher eventPublisher;
    private final BillingProperties properties;
    /** Every date and time is read from this clock, so tests can use a fixed one. */
    private final Clock clock;
    private final String billingTopic;

    public InvoiceService(InvoiceRepository invoiceRepository, PaymentRepository paymentRepository,
            EventPublisher eventPublisher, BillingProperties properties, Clock clock,
            @Value("${kafka.topic.billing:billing-events}") String billingTopic) {
        this.invoiceRepository = invoiceRepository;
        this.paymentRepository = paymentRepository;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
        this.clock = clock;
        this.billingTopic = billingTopic;
    }

    // ---------------------------------------------------------------- creation

    /**
     * Creates an invoice by hand (POST /invoices). An order or purchase order can have only one open (not
     * cancelled) invoice per type. This is checked first, for a clear 409. The unique open_key column also
     * makes the database refuse a second one when two requests arrive at the same time: the same 409.
     */
    @Transactional
    public InvoiceResponse create(CreateInvoiceRequest request) {
        if (request.type() == InvoiceType.SALES && request.purchaseOrderId() != null) {
            throw new BadRequestException("A SALES invoice cannot reference a purchase order");
        }
        if (request.type() == InvoiceType.PURCHASE && request.orderId() != null) {
            throw new BadRequestException("A PURCHASE invoice cannot reference a sales order");
        }
        if (hasOpenInvoice(request)) {
            throw openInvoiceExists(request);
        }

        LocalDate issueDate = today();
        LocalDate dueDate = request.dueDate();
        if (dueDate == null) {
            dueDate = defaultDueDate(issueDate);
        }
        BigDecimal taxRate = request.taxRate();
        if (taxRate == null) {
            taxRate = properties.taxRate();
        }
        Invoice invoice = Invoice.issue(request.type(), request.partyId().trim(), request.subtotal(), taxRate,
                issueDate, dueDate, now());
        invoice.setOrderId(request.orderId());
        invoice.setPurchaseOrderId(request.purchaseOrderId());
        invoice.setNotes(blankToNull(request.notes()));

        Invoice saved;
        try {
            saved = persistNew(invoice);
        } catch (DataIntegrityViolationException e) {
            if (isOpenKeyViolation(e)) {
                // Another request created an open invoice for the same order / purchase order just before this one.
                throw openInvoiceExists(request);
            }
            throw e;
        }
        log.info("Invoice {} ({} {}) created by {}", saved.getInvoiceNumber(), saved.getType(),
                saved.getTotalAmount(), SecurityUtils.currentUsername());
        return InvoiceResponse.from(saved);
    }

    /**
     * Creates the SALES invoice of a confirmed order (order event CONFIRMED). An order gets only one, however
     * often the event arrives; an empty result means it was already invoiced. {@code customerId} and
     * {@code totalAmount} must be the values order-service has for the order (BillingEventListener reads them
     * again), never the values of the event.
     *
     * <p>If a manual invoice for the same order is created at the same moment, the insert fails on open_key
     * with a DataIntegrityViolationException. The listener then treats the order as already invoiced.
     */
    @Transactional
    public Optional<InvoiceResponse> createSalesInvoiceForOrder(Long orderId, String customerId,
            BigDecimal totalAmount) {
        String sourceKey = "ORDER:" + orderId;
        boolean alreadyInvoiced = invoiceRepository.existsBySourceKey(sourceKey)
                || invoiceRepository.existsByTypeAndOrderId(InvoiceType.SALES, orderId);
        if (alreadyInvoiced) {
            log.info("Order {} already invoiced; CONFIRMED event ignored", orderId);
            return Optional.empty();
        }
        if (customerId == null || customerId.isBlank()) {
            throw new BadRequestException("Order " + orderId + " has no customerId; cannot invoice");
        }
        if (!isPositive(totalAmount)) {
            throw new BadRequestException("Order " + orderId + " has no positive totalAmount; cannot invoice");
        }
        LocalDate issueDate = today();
        Invoice invoice = Invoice.issue(InvoiceType.SALES, customerId.trim(), totalAmount, properties.taxRate(),
                issueDate, defaultDueDate(issueDate), now());
        invoice.setOrderId(orderId);
        invoice.setSourceKey(sourceKey);
        invoice.setNotes("Auto-generated for confirmed order #" + orderId);
        Invoice saved = persistNew(invoice);
        log.info("Auto-created SALES invoice {} for order {} ({})", saved.getInvoiceNumber(), orderId,
                saved.getTotalAmount());
        return Optional.of(InvoiceResponse.from(saved));
    }

    /**
     * Creates the PURCHASE invoice of a received purchase order (procurement event PO_RECEIVED). A purchase
     * order gets only one; an empty result means it was already invoiced. The PO number, supplier and total
     * must be the values procurement-service has for the purchase order, never the values of the event.
     */
    @Transactional
    public Optional<InvoiceResponse> createPurchaseInvoiceForPurchaseOrder(Long purchaseOrderId, String poNumber,
            String supplierId, BigDecimal totalAmount) {
        String sourceKey = "PO:" + purchaseOrderId;
        boolean alreadyInvoiced = invoiceRepository.existsBySourceKey(sourceKey)
                || invoiceRepository.existsByTypeAndPurchaseOrderId(InvoiceType.PURCHASE, purchaseOrderId);
        if (alreadyInvoiced) {
            log.info("Purchase order {} already invoiced; PO_RECEIVED event ignored", purchaseOrderId);
            return Optional.empty();
        }
        if (supplierId == null || supplierId.isBlank()) {
            throw new BadRequestException("Purchase order " + purchaseOrderId + " has no supplierId; cannot invoice");
        }
        if (!isPositive(totalAmount)) {
            throw new BadRequestException("Purchase order " + purchaseOrderId
                    + " has no positive totalAmount; cannot invoice");
        }
        LocalDate issueDate = today();
        Invoice invoice = Invoice.issue(InvoiceType.PURCHASE, supplierId.trim(), totalAmount, properties.taxRate(),
                issueDate, defaultDueDate(issueDate), now());
        invoice.setPurchaseOrderId(purchaseOrderId);
        invoice.setSourceKey(sourceKey);
        // The notes name the PO number, or "#<id>" when the purchase order has no number.
        String purchaseOrderName = poNumber;
        if (poNumber == null || poNumber.isBlank()) {
            purchaseOrderName = "#" + purchaseOrderId;
        }
        invoice.setNotes("Auto-generated for received purchase order " + purchaseOrderName);
        Invoice saved = persistNew(invoice);
        log.info("Auto-created PURCHASE invoice {} for PO {} ({})", saved.getInvoiceNumber(), purchaseOrderId,
                saved.getTotalAmount());
        return Optional.of(InvoiceResponse.from(saved));
    }

    /**
     * Cancels the open SALES invoice of a cancelled order (order event CANCELLED). An invoice that already
     * has payments is left unchanged, because the money has to be refunded first. Returns how many invoices
     * were cancelled.
     */
    @Transactional
    public int cancelSalesInvoicesForCancelledOrder(Long orderId) {
        List<Invoice> openInvoices = invoiceRepository.findByTypeAndOrderIdAndStatusNotForUpdate(InvoiceType.SALES,
                orderId, InvoiceStatus.CANCELLED);
        int cancelled = 0;
        for (Invoice invoice : openInvoices) {
            boolean hasPayments = invoice.hasPayments() || paymentRepository.existsByInvoice_Id(invoice.getId());
            if (hasPayments) {
                log.warn("Order {} was cancelled but invoice {} has payments ({}); left unchanged (refund needed)",
                        orderId, invoice.getInvoiceNumber(), invoice.getAmountPaid());
                continue;
            }
            invoice.cancel(now());
            publish(BillingEvent.INVOICE_CANCELLED, invoice, invoice.getTotalAmount());
            log.info("Invoice {} cancelled because order {} was cancelled", invoice.getInvoiceNumber(), orderId);
            cancelled++;
        }
        return cancelled;
    }

    // ---------------------------------------------------------------- read

    @Transactional(readOnly = true)
    public boolean hasSalesInvoiceForOrder(Long orderId) {
        return invoiceRepository.existsByTypeAndOrderId(InvoiceType.SALES, orderId);
    }

    /** True when the order has a SALES invoice that is not cancelled yet, so there is something to cancel. */
    @Transactional(readOnly = true)
    public boolean hasOpenSalesInvoiceForOrder(Long orderId) {
        return invoiceRepository.existsByTypeAndOrderIdAndStatusNot(InvoiceType.SALES, orderId,
                InvoiceStatus.CANCELLED);
    }

    @Transactional(readOnly = true)
    public boolean hasPurchaseInvoiceForPurchaseOrder(Long purchaseOrderId) {
        return invoiceRepository.existsByTypeAndPurchaseOrderId(InvoiceType.PURCHASE, purchaseOrderId);
    }

    /**
     * Lists invoices, newest first. Finance users filter as they like. A customer always gets only their own
     * SALES invoices and a supplier only their own PURCHASE invoices, whatever partyId they ask for. Asking
     * for the other invoice type, or a supplier account that is not linked yet, gives an empty page.
     */
    @Transactional(readOnly = true)
    public Page<InvoiceResponse> list(InvoiceStatus status, InvoiceType type, String partyId, int page, int size) {
        Pageable pageable = Paging.of(page, size, NEWEST_FIRST);
        InvoiceAccess.Scope scope = InvoiceAccess.currentScope();
        if (scope.all()) {
            return invoiceRepository.search(status, type, blankToNull(partyId), pageable).map(InvoiceResponse::from);
        }
        boolean asksForOtherType = type != null && type != scope.type();
        if (scope.none() || asksForOtherType) {
            return Page.empty(pageable);
        }
        return invoiceRepository.search(status, scope.type(), scope.partyId(), pageable)
                .map(InvoiceResponse::from);
    }

    @Transactional(readOnly = true)
    public InvoiceResponse get(Long id) {
        InvoiceAccess.Scope scope = InvoiceAccess.requireScope();
        Invoice invoice = find(id);
        InvoiceAccess.requireVisible(scope, invoice);
        return InvoiceResponse.from(invoice);
    }

    /**
     * The invoice of an order. Only invoices the caller may see count. Of those, the newest one that is not
     * cancelled is returned, or the newest cancelled one when there is no other.
     */
    @Transactional(readOnly = true)
    public InvoiceResponse getByOrder(Long orderId) {
        InvoiceAccess.Scope scope = InvoiceAccess.requireScope();
        List<Invoice> invoices = invoiceRepository.findByOrderIdOrderByCreatedAtDescIdDesc(orderId);
        if (invoices.isEmpty()) {
            throw new ResourceNotFoundException("No invoice found for order " + orderId);
        }
        List<Invoice> visible = invoices.stream().filter(scope::permits).toList();
        if (visible.isEmpty()) {
            throw new ForbiddenException("You do not have access to the invoices of order " + orderId);
        }
        return InvoiceResponse.from(firstNotCancelled(visible));
    }

    @Transactional(readOnly = true)
    public List<PaymentResponse> listPayments(Long invoiceId) {
        InvoiceAccess.Scope scope = InvoiceAccess.requireScope();
        Invoice invoice = find(invoiceId);
        InvoiceAccess.requireVisible(scope, invoice);
        return paymentRepository.findByInvoice_IdOrderByPaidAtAscIdAsc(invoiceId).stream()
                .map(PaymentResponse::from).toList();
    }

    /**
     * The numbers of GET /invoices/summary. The top-level totals and {@code receivables} are the SALES
     * invoices, {@code payables} the PURCHASE invoices; cancelled invoices are not in the totals.
     * overdueCount and countsByStatus count both types.
     */
    @Transactional(readOnly = true)
    public InvoiceSummaryResponse summary() {
        Map<InvoiceType, Totals> totalsByType = new EnumMap<>(InvoiceType.class);
        for (InvoiceTotals row : invoiceRepository.totalsByTypeExcluding(InvoiceStatus.CANCELLED)) {
            if (row.getType() != null) {
                totalsByType.put(row.getType(),
                        Totals.of(row.getTotalInvoiced(), row.getTotalPaid(), row.getTotalOutstanding()));
            }
        }
        // Every status gets an entry, 0 when no invoice has it.
        Map<InvoiceStatus, Long> countsByStatus = new EnumMap<>(InvoiceStatus.class);
        for (InvoiceStatus status : InvoiceStatus.values()) {
            countsByStatus.put(status, 0L);
        }
        for (StatusCount row : invoiceRepository.countByStatus()) {
            countsByStatus.put(row.getStatus(), row.getTotal());
        }
        Totals receivables = totalsByType.getOrDefault(InvoiceType.SALES, Totals.ZERO);
        Totals payables = totalsByType.getOrDefault(InvoiceType.PURCHASE, Totals.ZERO);
        return InvoiceSummaryResponse.of(receivables, payables, countsByStatus.get(InvoiceStatus.OVERDUE),
                countsByStatus);
    }

    // ---------------------------------------------------------------- payments & lifecycle

    /**
     * Records a payment on an invoice. The invoice row is locked first, so two payments at the same time
     * cannot both use the same balance. The rules for the amount and the status are in Invoice#applyPayment.
     */
    @Transactional
    public PaymentResponse recordPayment(Long invoiceId, RecordPaymentRequest request) {
        Invoice invoice = findForUpdate(invoiceId);
        Payment payment = invoice.applyPayment(request.amount(), request.method(), blankToNull(request.reference()),
                SecurityUtils.currentUsername(), now());
        Payment saved = paymentRepository.save(payment);
        publish(BillingEvent.PAYMENT_RECEIVED, invoice, saved.getAmount());
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            publish(BillingEvent.INVOICE_PAID, invoice, invoice.getTotalAmount());
        }
        log.info("Payment of {} recorded on invoice {} by {}; balance {} ({})", saved.getAmount(),
                invoice.getInvoiceNumber(), saved.getRecordedBy(), invoice.getBalanceDue(), invoice.getStatus());
        return PaymentResponse.from(saved);
    }

    /** Cancels an invoice. An invoice with payments cannot be cancelled (409). */
    @Transactional
    public InvoiceResponse cancel(Long invoiceId) {
        Invoice invoice = findForUpdate(invoiceId);
        boolean alreadyCancelled = invoice.getStatus() == InvoiceStatus.CANCELLED;
        if (!alreadyCancelled && paymentRepository.existsByInvoice_Id(invoiceId)) {
            throw new ConflictException("Invoice " + invoice.getInvoiceNumber()
                    + " has payments and cannot be cancelled");
        }
        // Invoice#cancel refuses an invoice that is already cancelled with its own message.
        invoice.cancel(now());
        publish(BillingEvent.INVOICE_CANCELLED, invoice, invoice.getTotalAmount());
        log.info("Invoice {} cancelled by {}", invoice.getInvoiceNumber(), SecurityUtils.currentUsername());
        return InvoiceResponse.from(invoice);
    }

    /**
     * Marks every ISSUED / PARTIALLY_PAID invoice that is past its due date as OVERDUE. Returns how many
     * were marked. Called by the daily job and by POST /invoices/overdue-check.
     */
    @Transactional
    public int markOverdueInvoices() {
        LocalDate today = today();
        LocalDateTime now = now();
        List<Invoice> candidates = invoiceRepository.findPastDueForUpdate(
                EnumSet.of(InvoiceStatus.ISSUED, InvoiceStatus.PARTIALLY_PAID), today);
        int marked = 0;
        for (Invoice invoice : candidates) {
            if (invoice.markOverdueIfPastDue(today, now)) {
                publish(BillingEvent.INVOICE_OVERDUE, invoice, invoice.getTotalAmount());
                marked++;
            }
        }
        if (marked > 0) {
            log.info("Marked {} invoice(s) OVERDUE", marked);
        }
        return marked;
    }

    // ---------------------------------------------------------------- helpers

    /** True when the order / purchase order of the request already has an open invoice of the same type. */
    private boolean hasOpenInvoice(CreateInvoiceRequest request) {
        if (request.orderId() != null) {
            boolean orderHasOpenInvoice = invoiceRepository.existsByTypeAndOrderIdAndStatusNot(request.type(),
                    request.orderId(), InvoiceStatus.CANCELLED);
            if (orderHasOpenInvoice) {
                return true;
            }
        }
        if (request.purchaseOrderId() != null) {
            return invoiceRepository.existsByTypeAndPurchaseOrderIdAndStatusNot(request.type(),
                    request.purchaseOrderId(), InvoiceStatus.CANCELLED);
        }
        return false;
    }

    /**
     * Saves a new invoice: fills its open_key, inserts it, gives it its number and publishes INVOICE_CREATED
     * (sent after the commit). A DataIntegrityViolationException means the database refused the insert, for
     * example because another open invoice already has the same open_key.
     */
    private Invoice persistNew(Invoice invoice) {
        invoice.reserveOpenKey();
        // saveAndFlush runs the INSERT right away: the invoice number needs the generated id.
        Invoice saved = invoiceRepository.saveAndFlush(invoice);
        saved.assignNumber();
        publish(BillingEvent.INVOICE_CREATED, saved, saved.getTotalAmount());
        return saved;
    }

    private static ConflictException openInvoiceExists(CreateInvoiceRequest request) {
        if (request.orderId() != null) {
            return new ConflictException("Order " + request.orderId() + " already has an open " + request.type()
                    + " invoice");
        }
        return new ConflictException("Purchase order " + request.purchaseOrderId() + " already has an open "
                + request.type() + " invoice");
    }

    /**
     * True when the insert was refused by the unique constraint on open_key. MySQL names the constraint in its
     * message ("Duplicate entry 'SALES:ORDER:7' for key 'invoices.uk_invoice_open_key'") and Hibernate reports
     * it as the constraint name, so both are looked at.
     */
    static boolean isOpenKeyViolation(DataIntegrityViolationException e) {
        // Look at the exception itself and at its causes, at most 10 levels deep.
        Throwable current = e;
        int depth = 0;
        while (current != null && depth < 10) {
            String constraintName = null;
            if (current instanceof ConstraintViolationException violation) {
                constraintName = violation.getConstraintName();
            }
            if (mentionsOpenKey(constraintName) || mentionsOpenKey(current.getMessage())) {
                return true;
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    private static boolean mentionsOpenKey(String text) {
        return text != null && text.toLowerCase(Locale.ROOT).contains(Invoice.OPEN_KEY_CONSTRAINT);
    }

    /** The first invoice of the list that is not cancelled, or the first one when all are cancelled. */
    private static Invoice firstNotCancelled(List<Invoice> invoices) {
        for (Invoice invoice : invoices) {
            if (invoice.getStatus() != InvoiceStatus.CANCELLED) {
                return invoice;
            }
        }
        return invoices.get(0);
    }

    private Invoice find(Long id) {
        return invoiceRepository.findById(id).orElseThrow(() -> notFound(id));
    }

    /** Loads the invoice and locks its row until the transaction ends. */
    private Invoice findForUpdate(Long id) {
        return invoiceRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
    }

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Invoice " + id + " not found");
    }

    /** Publishes a billing event for the invoice. Inside a transaction it is sent only after the commit. */
    private void publish(String eventType, Invoice invoice, BigDecimal amount) {
        eventPublisher.publish(billingTopic, invoice.getId(),
                BillingEvent.of(eventType, invoice, amount, Instant.now(clock)));
    }

    private LocalDate defaultDueDate(LocalDate issueDate) {
        return issueDate.plusDays(properties.paymentTermsDays());
    }

    private LocalDate today() {
        return LocalDate.now(clock);
    }

    /** The current time, cut to microseconds. */
    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.MICROS);
    }

    /** True when the amount, rounded to 2 decimals, is greater than 0. */
    private static boolean isPositive(BigDecimal amount) {
        return amount != null && Money.of(amount).signum() > 0;
    }

    /** Returns null for a null or blank text, otherwise the text without spaces around it. */
    private static String blankToNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
