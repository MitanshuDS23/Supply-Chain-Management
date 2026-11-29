package com.example.billing.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Daily job (setting billing.overdue-cron) that marks invoices past their due date as OVERDUE. */
@Component
@Slf4j
@RequiredArgsConstructor
public class OverdueScheduler {

    private final InvoiceService invoiceService;

    @Scheduled(cron = "${billing.overdue-cron:0 0 1 * * *}")
    public void run() {
        try {
            int marked = invoiceService.markOverdueInvoices();
            log.info("Scheduled overdue check finished: {} invoice(s) marked OVERDUE", marked);
        } catch (RuntimeException e) {
            log.error("Scheduled overdue check failed; it will run again at the next schedule", e);
        }
    }
}
