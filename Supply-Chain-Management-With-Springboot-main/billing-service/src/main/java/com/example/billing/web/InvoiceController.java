package com.example.billing.web;

import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.InvoiceType;
import com.example.billing.dto.CreateInvoiceRequest;
import com.example.billing.dto.InvoiceResponse;
import com.example.billing.dto.InvoiceSummaryResponse;
import com.example.billing.dto.PaymentResponse;
import com.example.billing.dto.RecordPaymentRequest;
import com.example.billing.service.InvoiceService;
import com.example.common.security.Authz;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REST endpoints for invoices and payments (reached through the gateway as /api/invoices). */
@RestController
@RequestMapping("/invoices")
@Validated
@RequiredArgsConstructor
public class InvoiceController {

    /** Finance sees everything; customers and suppliers only their own invoices (InvoiceService checks that). */
    private static final String VIEW = Authz.FINANCE + " or hasAnyRole('CUSTOMER','SUPPLIER')";

    private final InvoiceService invoiceService;

    /** 201 {@code {message, invoice}}. */
    @PostMapping
    @PreAuthorize(Authz.FINANCE)
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@Valid @RequestBody CreateInvoiceRequest request) {
        InvoiceResponse invoice = invoiceService.create(request);
        return body("Invoice " + invoice.invoiceNumber() + " created", invoice);
    }

    @GetMapping
    @PreAuthorize(VIEW)
    public Page<InvoiceResponse> list(@RequestParam(required = false) InvoiceStatus status,
            @RequestParam(required = false) InvoiceType type,
            @RequestParam(required = false) String partyId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return invoiceService.list(status, type, partyId, page, size);
    }

    @GetMapping("/summary")
    @PreAuthorize(Authz.FINANCE)
    public InvoiceSummaryResponse summary() {
        return invoiceService.summary();
    }

    /** Runs the overdue check now instead of waiting for the daily job. */
    @PostMapping("/overdue-check")
    @PreAuthorize(Authz.FINANCE)
    public Map<String, Object> overdueCheck() {
        int marked = invoiceService.markOverdueInvoices();
        return Map.of("message", marked + " invoice(s) marked OVERDUE", "markedOverdue", marked);
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    public InvoiceResponse get(@PathVariable Long id) {
        return invoiceService.get(id);
    }

    @GetMapping("/order/{orderId}")
    @PreAuthorize(VIEW)
    public InvoiceResponse getByOrder(@PathVariable Long orderId) {
        return invoiceService.getByOrder(orderId);
    }

    @PostMapping("/{id}/payments")
    @PreAuthorize(Authz.FINANCE)
    @ResponseStatus(HttpStatus.CREATED)
    public PaymentResponse recordPayment(@PathVariable Long id, @Valid @RequestBody RecordPaymentRequest request) {
        return invoiceService.recordPayment(id, request);
    }

    @GetMapping("/{id}/payments")
    @PreAuthorize(VIEW)
    public List<PaymentResponse> listPayments(@PathVariable Long id) {
        return invoiceService.listPayments(id);
    }

    /** 200 {@code {message, invoice}}. */
    @PutMapping("/{id}/cancel")
    @PreAuthorize(Authz.FINANCE)
    public Map<String, Object> cancel(@PathVariable Long id) {
        InvoiceResponse invoice = invoiceService.cancel(id);
        return body("Invoice " + invoice.invoiceNumber() + " cancelled", invoice);
    }

    /** Builds the {@code {message, invoice}} answer. A LinkedHashMap keeps "message" first in the JSON. */
    private static Map<String, Object> body(String message, InvoiceResponse invoice) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("invoice", invoice);
        return body;
    }
}
