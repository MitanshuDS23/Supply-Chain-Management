package com.example.billing.service;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.repository.InvoiceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

/**
 * Runs once at start-up. It fills open_key on open invoices that were created before that column existed, so
 * the rule "one open invoice per order / purchase order" covers them too. (Hibernate's ddl-auto has already
 * added the column and its unique constraint by then.) Running it again changes nothing, and a failure is
 * only logged: it never stops the service.
 *
 * <p>If old data has several open invoices for one order, only the oldest gets the key and the others keep
 * NULL. Until finance cancels those, InvoiceService#create still refuses a new invoice for that order
 * because of its own check.
 */
@Component
@Slf4j
@RequiredArgsConstructor
class OpenKeyBackfill implements ApplicationRunner {

    private final InvoiceRepository invoiceRepository;

    @Override
    public void run(ApplicationArguments args) {
        try {
            int updated = invoiceRepository.backfillOpenKeys(Invoice.ORDER_KEY_INFIX, Invoice.PO_KEY_INFIX,
                    InvoiceStatus.CANCELLED.name());
            if (updated > 0) {
                log.info("Backfilled open_key on {} existing open invoice(s)", updated);
            }
        } catch (RuntimeException e) {
            log.warn("Could not backfill invoice open keys (new invoices are still protected): {}", e.getMessage());
        }
    }
}
