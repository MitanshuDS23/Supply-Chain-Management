package com.example.billing.service;

import com.example.billing.config.BillingProperties;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.InvoiceType;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentMethod;
import com.example.billing.dto.CreateInvoiceRequest;
import com.example.billing.dto.InvoiceResponse;
import com.example.billing.dto.InvoiceSummaryResponse;
import com.example.billing.dto.RecordPaymentRequest;
import com.example.billing.events.BillingEvent;
import com.example.billing.repository.InvoiceRepository;
import com.example.billing.repository.InvoiceTotals;
import com.example.billing.repository.PaymentRepository;
import com.example.billing.repository.StatusCount;
import com.example.common.events.EventPublisher;
import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import com.example.common.web.ForbiddenException;
import com.example.common.web.ResourceNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.sql.SQLIntegrityConstraintViolationException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvoiceServiceTest {

    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-16T10:00:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 16);
    private static final String TOPIC = "billing-events";

    @Mock
    private InvoiceRepository invoiceRepository;
    @Mock
    private PaymentRepository paymentRepository;
    @Mock
    private EventPublisher eventPublisher;

    private InvoiceService service;

    @BeforeEach
    void setUp() {
        service = new InvoiceService(invoiceRepository, paymentRepository, eventPublisher,
                new BillingProperties(new BigDecimal("0.18"), 30, "0 0 1 * * *"), CLOCK, TOPIC);
    }

    @AfterEach
    void tearDown() {
        TestSecurity.clear();
    }

    private static BigDecimal m(String v) {
        return new BigDecimal(v);
    }

    private void persistAssignsId(long id) {
        when(invoiceRepository.saveAndFlush(any(Invoice.class))).thenAnswer(inv -> {
            Invoice i = inv.getArgument(0);
            i.setId(id);
            return i;
        });
    }

    private Invoice savedInvoice() {
        ArgumentCaptor<Invoice> saved = ArgumentCaptor.forClass(Invoice.class);
        verify(invoiceRepository).saveAndFlush(saved.capture());
        return saved.getValue();
    }

    private static Invoice existing(long id, String party, String subtotal) {
        return existing(id, InvoiceType.SALES, party, subtotal);
    }

    private static Invoice existing(long id, InvoiceType type, String party, String subtotal) {
        Invoice i = Invoice.issue(type, party, m(subtotal), m("0.18"), TODAY, TODAY.plusDays(30),
                LocalDateTime.now(CLOCK));
        i.setId(id);
        i.assignNumber();
        return i;
    }

    private List<BillingEvent> publishedEvents(int expected) {
        ArgumentCaptor<BillingEvent> captor = ArgumentCaptor.forClass(BillingEvent.class);
        verify(eventPublisher, times(expected)).publish(eq(TOPIC), any(), captor.capture());
        return captor.getAllValues();
    }

    /** What Spring makes of MySQL's duplicate-key error on the given unique key. */
    private static DataIntegrityViolationException duplicateKey(String entry, String key) {
        return new DataIntegrityViolationException("could not execute statement",
                new SQLIntegrityConstraintViolationException(
                        "Duplicate entry '" + entry + "' for key 'invoices." + key + "'", "23000", 1062));
    }

    private static CreateInvoiceRequest manual(InvoiceType type, String party, Long orderId, Long purchaseOrderId) {
        return new CreateInvoiceRequest(type, party, m("100"), orderId, purchaseOrderId, null, null, null);
    }

    // ------------------------------------------------------------ idempotent invoice creation from events

    @Test
    void confirmedOrderCreatesSalesInvoiceForCustomer() {
        persistAssignsId(4);
        InvoiceResponse r = service.createSalesInvoiceForOrder(7L, "customer", m("25.0")).orElseThrow();

        assertThat(r.type()).isEqualTo(InvoiceType.SALES);
        assertThat(r.partyId()).isEqualTo("customer");
        assertThat(r.orderId()).isEqualTo(7L);
        assertThat(r.subtotal()).isEqualTo(m("25.00"));
        assertThat(r.totalAmount()).isEqualTo(m("29.50"));
        assertThat(r.taxRate()).isEqualTo(m("0.18"));
        assertThat(r.issueDate()).isEqualTo(TODAY);
        assertThat(r.dueDate()).isEqualTo(TODAY.plusDays(30));
        assertThat(r.invoiceNumber()).isEqualTo("INV-20261116-00004");
        Invoice saved = savedInvoice();
        assertThat(saved.getSourceKey()).isEqualTo("ORDER:7");
        // the automatic invoice claims the same open key as a manual one would
        assertThat(saved.getOpenKey()).isEqualTo("SALES:ORDER:7");

        BillingEvent e = publishedEvents(1).get(0);
        assertThat(e.eventType()).isEqualTo("INVOICE_CREATED");
        assertThat(e.invoiceType()).isEqualTo("SALES");
        assertThat(e.amount()).isEqualTo(m("29.50"));
        assertThat(e.balanceDue()).isEqualTo(m("29.50"));
        assertThat(e.invoiceNumber()).isEqualTo("INV-20261116-00004");
    }

    @Test
    void redeliveredConfirmedOrderDoesNotCreateSecondInvoice() {
        when(invoiceRepository.existsBySourceKey("ORDER:7")).thenReturn(true);
        assertThat(service.createSalesInvoiceForOrder(7L, "customer", m("25"))).isEmpty();
        verify(invoiceRepository, never()).saveAndFlush(any());
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void manualSalesInvoiceForOrderAlsoPreventsAutoInvoice() {
        when(invoiceRepository.existsBySourceKey("ORDER:7")).thenReturn(false);
        when(invoiceRepository.existsByTypeAndOrderId(InvoiceType.SALES, 7L)).thenReturn(true);
        assertThat(service.createSalesInvoiceForOrder(7L, "customer", m("25"))).isEmpty();
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void autoInvoiceRacingAManualOneFailsOnTheOpenKeyWithoutPublishing() {
        when(invoiceRepository.saveAndFlush(any(Invoice.class)))
                .thenThrow(duplicateKey("SALES:ORDER:7", "uk_invoice_open_key"));
        // the listener catches this and treats the order as already invoiced (BillingEventListenerTest)
        assertThatThrownBy(() -> service.createSalesInvoiceForOrder(7L, "customer", m("25")))
                .isInstanceOf(DataIntegrityViolationException.class);
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void orderEventWithoutCustomerOrAmountIsRejected() {
        assertThatThrownBy(() -> service.createSalesInvoiceForOrder(7L, " ", m("25")))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.createSalesInvoiceForOrder(7L, "customer", null))
                .isInstanceOf(BadRequestException.class);
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void receivedPurchaseOrderCreatesPurchaseInvoiceOnce() {
        persistAssignsId(5);
        InvoiceResponse r = service.createPurchaseInvoiceForPurchaseOrder(3L, "PO-20261116-0003", "SUP-1001",
                m("500.0")).orElseThrow();
        assertThat(r.type()).isEqualTo(InvoiceType.PURCHASE);
        assertThat(r.partyId()).isEqualTo("SUP-1001");
        assertThat(r.purchaseOrderId()).isEqualTo(3L);
        assertThat(r.totalAmount()).isEqualTo(m("590.00"));
        assertThat(r.notes()).contains("PO-20261116-0003");
        assertThat(savedInvoice().getOpenKey()).isEqualTo("PURCHASE:PO:3");

        when(invoiceRepository.existsBySourceKey("PO:3")).thenReturn(true);
        assertThat(service.createPurchaseInvoiceForPurchaseOrder(3L, "PO-20261116-0003", "SUP-1001", m("500")))
                .isEmpty();
        verify(invoiceRepository, times(1)).saveAndFlush(any());
    }

    // ------------------------------------------------------------ manual creation, one open invoice per order / PO

    @Test
    void manualCreateRejectsSecondOpenInvoiceForSameOrder() {
        TestSecurity.login("finance", "FINANCE");
        when(invoiceRepository.existsByTypeAndOrderIdAndStatusNot(InvoiceType.SALES, 7L, InvoiceStatus.CANCELLED))
                .thenReturn(true);
        assertThatThrownBy(() -> service.create(manual(InvoiceType.SALES, "customer", 7L, null)))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 7 already has an open SALES invoice");
        verify(invoiceRepository, never()).saveAndFlush(any());
    }

    @Test
    void manualCreateRejectsSecondOpenInvoiceForSamePurchaseOrder() {
        TestSecurity.login("finance", "FINANCE");
        when(invoiceRepository.existsByTypeAndPurchaseOrderIdAndStatusNot(InvoiceType.PURCHASE, 3L,
                InvoiceStatus.CANCELLED)).thenReturn(true);
        assertThatThrownBy(() -> service.create(manual(InvoiceType.PURCHASE, "SUP-1001", null, 3L)))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Purchase order 3 already has an open PURCHASE invoice");
    }

    @Test
    void manualCreateClaimsTheOpenKeyOfItsOrderOrPurchaseOrder() {
        TestSecurity.login("finance", "FINANCE");
        persistAssignsId(9);
        service.create(manual(InvoiceType.SALES, "customer", 7L, null));
        assertThat(savedInvoice().getOpenKey()).isEqualTo("SALES:ORDER:7");
    }

    @Test
    void manualPurchaseInvoiceClaimsThePurchaseOrderKey() {
        TestSecurity.login("finance", "FINANCE");
        persistAssignsId(9);
        service.create(manual(InvoiceType.PURCHASE, "SUP-1001", null, 3L));
        assertThat(savedInvoice().getOpenKey()).isEqualTo("PURCHASE:PO:3");
    }

    @Test
    void manualInvoiceWithoutReferenceHasNoOpenKey() {
        TestSecurity.login("finance", "FINANCE");
        persistAssignsId(9);
        service.create(manual(InvoiceType.SALES, "customer", null, null));
        assertThat(savedInvoice().getOpenKey()).isNull();
    }

    @Test
    void concurrentDuplicateRejectedByTheOpenKeyConstraintIs409() {
        TestSecurity.login("finance", "FINANCE");
        // both requests passed the existence check; the database refuses the second insert
        when(invoiceRepository.saveAndFlush(any(Invoice.class))).thenThrow(
                duplicateKey("SALES:ORDER:7", "uk_invoice_open_key"),
                duplicateKey("PURCHASE:PO:3", "uk_invoice_open_key"));
        assertThatThrownBy(() -> service.create(manual(InvoiceType.SALES, "customer", 7L, null)))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Order 7 already has an open SALES invoice");
        assertThatThrownBy(() -> service.create(manual(InvoiceType.PURCHASE, "SUP-1001", null, 3L)))
                .isInstanceOf(ConflictException.class)
                .hasMessage("Purchase order 3 already has an open PURCHASE invoice");
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void otherIntegrityViolationsAreNotReportedAsOpenInvoiceConflicts() {
        TestSecurity.login("finance", "FINANCE");
        DataIntegrityViolationException other = new DataIntegrityViolationException("could not execute statement",
                new java.sql.SQLDataException("Data truncation: Data too long for column 'notes'", "22001", 1406));
        when(invoiceRepository.saveAndFlush(any(Invoice.class))).thenThrow(other);
        assertThatThrownBy(() -> service.create(manual(InvoiceType.SALES, "customer", 7L, null))).isSameAs(other);
        assertThat(InvoiceService.isOpenKeyViolation(duplicateKey("ORDER:7", "uk_invoice_source_key"))).isFalse();
        assertThat(InvoiceService.isOpenKeyViolation(duplicateKey("SALES:ORDER:7", "uk_invoice_open_key"))).isTrue();
    }

    @Test
    void manualCreateUsesExplicitTaxRateAndDueDate() {
        TestSecurity.login("finance", "FINANCE");
        persistAssignsId(9);
        InvoiceResponse r = service.create(new CreateInvoiceRequest(InvoiceType.SALES, "customer", m("100"), null,
                null, m("0.05"), TODAY.plusDays(7), "note"));
        assertThat(r.taxAmount()).isEqualTo(m("5.00"));
        assertThat(r.totalAmount()).isEqualTo(m("105.00"));
        assertThat(r.dueDate()).isEqualTo(TODAY.plusDays(7));
        assertThat(r.status()).isEqualTo(InvoiceStatus.ISSUED);
    }

    @Test
    void manualCreateRejectsMismatchedReferences() {
        TestSecurity.login("finance", "FINANCE");
        assertThatThrownBy(() -> service.create(new CreateInvoiceRequest(InvoiceType.SALES, "c", m("10"), null, 3L,
                null, null, null))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.create(new CreateInvoiceRequest(InvoiceType.PURCHASE, "s", m("10"), 7L,
                null, null, null, null))).isInstanceOf(BadRequestException.class);
    }

    // ------------------------------------------------------------ payments

    @Test
    void fullPaymentPublishesPaymentReceivedAndInvoicePaid() {
        TestSecurity.login("finance", "FINANCE");
        Invoice invoice = existing(4, "customer", "25");
        when(invoiceRepository.findByIdForUpdate(4L)).thenReturn(Optional.of(invoice));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> {
            Payment p = inv.getArgument(0);
            p.setId(1L);
            return p;
        });

        var payment = service.recordPayment(4L, new RecordPaymentRequest(m("29.5"), PaymentMethod.CARD, "TX-1"));

        assertThat(payment.amount()).isEqualTo(m("29.50"));
        assertThat(payment.invoiceId()).isEqualTo(4L);
        assertThat(payment.recordedBy()).isEqualTo("finance");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PAID);
        List<BillingEvent> events = publishedEvents(2);
        assertThat(events).extracting(BillingEvent::eventType).containsExactly("PAYMENT_RECEIVED", "INVOICE_PAID");
        assertThat(events.get(0).amount()).isEqualTo(m("29.50"));
        assertThat(events.get(1).balanceDue()).isEqualTo(m("0.00"));
    }

    @Test
    void partialPaymentPublishesOnlyPaymentReceived() {
        TestSecurity.login("finance", "FINANCE");
        Invoice invoice = existing(4, "customer", "25");
        when(invoiceRepository.findByIdForUpdate(4L)).thenReturn(Optional.of(invoice));
        when(paymentRepository.save(any(Payment.class))).thenAnswer(inv -> inv.getArgument(0));

        service.recordPayment(4L, new RecordPaymentRequest(m("10"), PaymentMethod.CASH, null));

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
        assertThat(publishedEvents(1).get(0).balanceDue()).isEqualTo(m("19.50"));
    }

    @Test
    void overpaymentIsConflictAndNothingIsSaved() {
        TestSecurity.login("finance", "FINANCE");
        when(invoiceRepository.findByIdForUpdate(4L)).thenReturn(Optional.of(existing(4, "customer", "25")));
        assertThatThrownBy(() -> service.recordPayment(4L,
                new RecordPaymentRequest(m("100"), PaymentMethod.CASH, null))).isInstanceOf(ConflictException.class);
        verify(paymentRepository, never()).save(any());
        verify(eventPublisher, never()).publish(anyString(), any(), any());
    }

    @Test
    void paymentOnMissingInvoiceIs404() {
        when(invoiceRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.recordPayment(99L,
                new RecordPaymentRequest(m("1"), PaymentMethod.CASH, null)))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void cancelWithRecordedPaymentsIsConflict() {
        TestSecurity.login("finance", "FINANCE");
        when(invoiceRepository.findByIdForUpdate(4L)).thenReturn(Optional.of(existing(4, "customer", "25")));
        when(paymentRepository.existsByInvoice_Id(4L)).thenReturn(true);
        assertThatThrownBy(() -> service.cancel(4L)).isInstanceOf(ConflictException.class);
    }

    @Test
    void cancelReleasesTheOpenKeySoTheOrderCanBeInvoicedAgain() {
        TestSecurity.login("finance", "FINANCE");
        Invoice invoice = existing(4, "customer", "25");
        invoice.setOrderId(7L);
        invoice.reserveOpenKey();
        assertThat(invoice.getOpenKey()).isEqualTo("SALES:ORDER:7");
        when(invoiceRepository.findByIdForUpdate(4L)).thenReturn(Optional.of(invoice));

        InvoiceResponse r = service.cancel(4L);

        assertThat(r.status()).isEqualTo(InvoiceStatus.CANCELLED);
        assertThat(invoice.getOpenKey()).isNull();
        assertThat(publishedEvents(1).get(0).eventType()).isEqualTo("INVOICE_CANCELLED");
    }

    @Test
    void cancelledOrderCancelsOnlyUnpaidSalesInvoices() {
        Invoice unpaid = existing(4, "customer", "25");
        unpaid.setOrderId(7L);
        unpaid.reserveOpenKey();
        Invoice paid = existing(5, "customer", "25");
        paid.applyPayment(m("1"), PaymentMethod.CASH, null, "f", LocalDateTime.now(CLOCK));
        when(invoiceRepository.findByTypeAndOrderIdAndStatusNotForUpdate(InvoiceType.SALES, 7L,
                InvoiceStatus.CANCELLED)).thenReturn(List.of(unpaid, paid));
        when(paymentRepository.existsByInvoice_Id(4L)).thenReturn(false);

        assertThat(service.cancelSalesInvoicesForCancelledOrder(7L)).isEqualTo(1);
        assertThat(unpaid.getStatus()).isEqualTo(InvoiceStatus.CANCELLED);
        assertThat(unpaid.getOpenKey()).isNull();
        assertThat(paid.getStatus()).isEqualTo(InvoiceStatus.PARTIALLY_PAID);
        assertThat(publishedEvents(1).get(0).eventType()).isEqualTo("INVOICE_CANCELLED");
    }

    @Test
    void anOpenSalesInvoiceForAnOrderIsOneThatIsNotCancelled() {
        when(invoiceRepository.existsByTypeAndOrderIdAndStatusNot(InvoiceType.SALES, 7L, InvoiceStatus.CANCELLED))
                .thenReturn(true);
        assertThat(service.hasOpenSalesInvoiceForOrder(7L)).isTrue();
    }

    // ------------------------------------------------------------ overdue

    @Test
    void overdueCheckMarksPastDueInvoicesAndPublishes() {
        Invoice pastDue = Invoice.issue(InvoiceType.SALES, "customer", m("10"), m("0.18"), TODAY.minusDays(40),
                TODAY.minusDays(10), LocalDateTime.now(CLOCK));
        pastDue.setId(8L);
        pastDue.assignNumber();
        when(invoiceRepository.findPastDueForUpdate(anyCollection(), eq(TODAY))).thenReturn(List.of(pastDue));

        assertThat(service.markOverdueInvoices()).isEqualTo(1);
        assertThat(pastDue.getStatus()).isEqualTo(InvoiceStatus.OVERDUE);
        assertThat(publishedEvents(1).get(0).eventType()).isEqualTo("INVOICE_OVERDUE");
    }

    // ------------------------------------------------------------ summary

    private static InvoiceTotals totals(InvoiceType type, String invoiced, String paid, String outstanding) {
        return new InvoiceTotals() {
            @Override
            public InvoiceType getType() {
                return type;
            }

            @Override
            public BigDecimal getTotalInvoiced() {
                return invoiced == null ? null : m(invoiced);
            }

            @Override
            public BigDecimal getTotalPaid() {
                return paid == null ? null : m(paid);
            }

            @Override
            public BigDecimal getTotalOutstanding() {
                return outstanding == null ? null : m(outstanding);
            }
        };
    }

    private static StatusCount count(InvoiceStatus status, long total) {
        return new StatusCount() {
            @Override
            public InvoiceStatus getStatus() {
                return status;
            }

            @Override
            public long getTotal() {
                return total;
            }
        };
    }

    @Test
    void summaryReportsReceivablesAtTopLevelAndPayablesSeparately() {
        when(invoiceRepository.totalsByTypeExcluding(InvoiceStatus.CANCELLED)).thenReturn(List.of(
                totals(InvoiceType.SALES, "1279.09", "288.18", "990.91"),
                totals(InvoiceType.PURCHASE, "1028.08", "0", "1028.08")));
        when(invoiceRepository.countByStatus()).thenReturn(List.of(count(InvoiceStatus.ISSUED, 5),
                count(InvoiceStatus.OVERDUE, 2), count(InvoiceStatus.CANCELLED, 3)));

        InvoiceSummaryResponse s = service.summary();

        // receivables and payables are no longer added together (2307.17 / 2018.99 before)
        assertThat(s.totalInvoiced()).isEqualTo(m("1279.09"));
        assertThat(s.totalPaid()).isEqualTo(m("288.18"));
        assertThat(s.totalOutstanding()).isEqualTo(m("990.91"));
        assertThat(s.receivables()).isEqualTo(new InvoiceSummaryResponse.Totals(m("1279.09"), m("288.18"),
                m("990.91")));
        assertThat(s.payables()).isEqualTo(new InvoiceSummaryResponse.Totals(m("1028.08"), m("0.00"),
                m("1028.08")));
        assertThat(s.overdueCount()).isEqualTo(2);
        assertThat(s.countsByStatus()).containsEntry(InvoiceStatus.ISSUED, 5L)
                .containsEntry(InvoiceStatus.PAID, 0L).containsEntry(InvoiceStatus.CANCELLED, 3L)
                .hasSize(InvoiceStatus.values().length);
    }

    @Test
    void summaryWithOnlyPurchaseInvoicesHasZeroReceivables() {
        when(invoiceRepository.totalsByTypeExcluding(InvoiceStatus.CANCELLED))
                .thenReturn(List.of(totals(InvoiceType.PURCHASE, "590", "90.5", "499.5")));
        when(invoiceRepository.countByStatus()).thenReturn(List.of());

        InvoiceSummaryResponse s = service.summary();

        assertThat(s.totalInvoiced()).isEqualTo(m("0.00"));
        assertThat(s.totalPaid()).isEqualTo(m("0.00"));
        assertThat(s.totalOutstanding()).isEqualTo(m("0.00"));
        assertThat(s.receivables()).isEqualTo(InvoiceSummaryResponse.Totals.ZERO);
        assertThat(s.payables()).isEqualTo(new InvoiceSummaryResponse.Totals(m("590.00"), m("90.50"),
                m("499.50")));
        assertThat(s.overdueCount()).isZero();
    }

    @Test
    void summaryWithoutInvoicesIsAllZero() {
        when(invoiceRepository.totalsByTypeExcluding(InvoiceStatus.CANCELLED)).thenReturn(List.of());
        when(invoiceRepository.countByStatus()).thenReturn(List.of());

        InvoiceSummaryResponse s = service.summary();

        assertThat(s.totalOutstanding()).isEqualTo(m("0.00"));
        assertThat(s.receivables()).isEqualTo(InvoiceSummaryResponse.Totals.ZERO);
        assertThat(s.payables()).isEqualTo(InvoiceSummaryResponse.Totals.ZERO);
        assertThat(s.countsByStatus()).hasSize(InvoiceStatus.values().length).containsValue(0L);
    }

    // ------------------------------------------------------------ visibility: lists

    @Test
    void customerListIsForcedToOwnSalesInvoices() {
        TestSecurity.login("customer", "CUSTOMER");
        when(invoiceRepository.search(isNull(), eq(InvoiceType.SALES), eq("customer"), any(Pageable.class)))
                .thenReturn(Page.empty());
        service.list(null, null, "someone-else", 0, 20);
        verify(invoiceRepository).search(isNull(), eq(InvoiceType.SALES), eq("customer"), any(Pageable.class));
    }

    @Test
    void customerAskingForPurchaseInvoicesGetsAnEmptyPage() {
        TestSecurity.login("SUP-1001", "CUSTOMER"); // a customer whose username looks like a supplier id
        Page<InvoiceResponse> page = service.list(null, InvoiceType.PURCHASE, "SUP-1001", 0, 20);
        assertThat(page.getContent()).isEmpty();
        assertThat(page.getTotalElements()).isZero();
        verifyNoInteractions(invoiceRepository);
    }

    @Test
    void linkedSupplierListIsForcedToPurchaseInvoicesOfItsSupplierRecord() {
        TestSecurity.loginSupplier("acme-login", "SUP-1001");
        when(invoiceRepository.search(eq(InvoiceStatus.ISSUED), eq(InvoiceType.PURCHASE), eq("SUP-1001"),
                any(Pageable.class))).thenReturn(Page.empty());
        service.list(InvoiceStatus.ISSUED, InvoiceType.PURCHASE, "SUP-9999", 0, 20);
        verify(invoiceRepository).search(eq(InvoiceStatus.ISSUED), eq(InvoiceType.PURCHASE), eq("SUP-1001"),
                any(Pageable.class));
        assertThat(service.list(null, InvoiceType.SALES, null, 0, 20).getContent()).isEmpty();
    }

    @Test
    void unlinkedSupplierListIsEmpty() {
        TestSecurity.login("SUP-1003", "SUPPLIER"); // self-registered, no supplierId claim
        assertThat(service.list(null, null, null, 0, 20).getContent()).isEmpty();
        assertThat(service.list(null, InvoiceType.PURCHASE, "SUP-1003", 0, 20).getContent()).isEmpty();
        verifyNoInteractions(invoiceRepository);
    }

    @Test
    void financeListHonoursPartyFilter() {
        TestSecurity.login("finance", "FINANCE");
        when(invoiceRepository.search(isNull(), eq(InvoiceType.PURCHASE), eq("SUP-1"), any(Pageable.class)))
                .thenReturn(Page.empty());
        service.list(null, InvoiceType.PURCHASE, "SUP-1", 0, 20);
        verify(invoiceRepository).search(isNull(), eq(InvoiceType.PURCHASE), eq("SUP-1"), any(Pageable.class));
    }

    @Test
    void listRejectsPagesWhoseOffsetOverflows() {
        TestSecurity.login("finance", "FINANCE");
        assertThatThrownBy(() -> service.list(null, null, null, Integer.MAX_VALUE, 2))
                .isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.list(null, null, null, -1, 20)).isInstanceOf(BadRequestException.class);
        verifyNoInteractions(invoiceRepository);
    }

    // ------------------------------------------------------------ visibility: single invoices, payments, by order

    @Test
    void customerCannotReadSomeoneElsesInvoiceOrPayments() {
        TestSecurity.login("mallory", "CUSTOMER");
        when(invoiceRepository.findById(4L)).thenReturn(Optional.of(existing(4, "customer", "25")));
        assertThatThrownBy(() -> service.get(4L)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.listPayments(4L)).isInstanceOf(ForbiddenException.class);
        verify(paymentRepository, never()).findByInvoice_IdOrderByPaidAtAscIdAsc(any());
    }

    @Test
    void customerCannotReadPurchaseInvoiceAddressedToItsUsername() {
        TestSecurity.login("SUP-1004", "CUSTOMER");
        when(invoiceRepository.findById(14L))
                .thenReturn(Optional.of(existing(14, InvoiceType.PURCHASE, "SUP-1004", "25")));
        assertThatThrownBy(() -> service.get(14L)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.listPayments(14L)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void linkedSupplierReadsOwnPurchaseInvoiceIgnoringCase() {
        TestSecurity.loginSupplier("acme-login", "SUP-1001");
        when(invoiceRepository.findById(5L))
                .thenReturn(Optional.of(existing(5, InvoiceType.PURCHASE, "sup-1001", "25")));
        when(paymentRepository.findByInvoice_IdOrderByPaidAtAscIdAsc(5L)).thenReturn(List.of());
        assertThat(service.get(5L).partyId()).isEqualTo("sup-1001");
        assertThat(service.listPayments(5L)).isEmpty();
    }

    @Test
    void supplierCannotReadSalesInvoiceAddressedToItsSupplierId() {
        TestSecurity.loginSupplier("acme-login", "SUP-1001");
        when(invoiceRepository.findById(6L)).thenReturn(Optional.of(existing(6, InvoiceType.SALES, "SUP-1001", "25")));
        assertThatThrownBy(() -> service.get(6L)).isInstanceOf(ForbiddenException.class);
    }

    @Test
    void customerReadsOwnSalesInvoiceIgnoringCase() {
        TestSecurity.login("Alice", "CUSTOMER");
        when(invoiceRepository.findById(4L)).thenReturn(Optional.of(existing(4, "alice", "25")));
        assertThat(service.get(4L).id()).isEqualTo(4L);
    }

    @Test
    void unlinkedSupplierIsRefusedEveryInvoiceReadBeforeAnyLookup() {
        TestSecurity.login("SUP-1003", "SUPPLIER");
        assertThatThrownBy(() -> service.get(9L)).isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("not linked");
        assertThatThrownBy(() -> service.getByOrder(7L)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> service.listPayments(9L)).isInstanceOf(ForbiddenException.class);
        verifyNoInteractions(invoiceRepository, paymentRepository);
    }

    @Test
    void byOrderPrefersOpenInvoice() {
        TestSecurity.login("finance", "FINANCE");
        Invoice cancelled = existing(5, "customer", "25");
        cancelled.cancel(LocalDateTime.now(CLOCK));
        Invoice open = existing(4, "customer", "25");
        when(invoiceRepository.findByOrderIdOrderByCreatedAtDescIdDesc(7L)).thenReturn(List.of(cancelled, open));
        assertThat(service.getByOrder(7L).id()).isEqualTo(4L);

        when(invoiceRepository.findByOrderIdOrderByCreatedAtDescIdDesc(8L)).thenReturn(List.of());
        assertThatThrownBy(() -> service.getByOrder(8L)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void byOrderOnlyConsidersInvoicesTheCallerMaySee() {
        TestSecurity.login("customer", "CUSTOMER");
        Invoice ownCancelled = existing(5, "customer", "25");
        ownCancelled.cancel(LocalDateTime.now(CLOCK));
        Invoice othersOpen = existing(6, "someone-else", "25");
        when(invoiceRepository.findByOrderIdOrderByCreatedAtDescIdDesc(7L))
                .thenReturn(List.of(othersOpen, ownCancelled));
        assertThat(service.getByOrder(7L).id()).isEqualTo(5L);

        when(invoiceRepository.findByOrderIdOrderByCreatedAtDescIdDesc(8L)).thenReturn(List.of(othersOpen));
        assertThatThrownBy(() -> service.getByOrder(8L)).isInstanceOf(ForbiddenException.class);
    }
}
