package com.example.procurement.service;

import com.example.procurement.domain.PurchaseOrder;
import com.example.procurement.repository.PurchaseOrderRepository;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

/** Saves a new purchase order and gives it its number "PO-yyyyMMdd-<4-digit id>". */
final class PurchaseOrderNumbers {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyyMMdd");

    private PurchaseOrderNumbers() {
    }

    /** Builds the number from the day the PO was created (UTC) and its id, for example "PO-20261116-0007". */
    static String format(Instant createdAt, Long id) {
        Instant created = createdAt;
        if (created == null) {
            created = Instant.now();
        }
        LocalDate day = LocalDate.ofInstant(created, ZoneOffset.UTC);
        return "PO-" + DATE.format(day) + "-" + String.format("%04d", id);
    }

    /**
     * Saves the new PO and sets its number. The number contains the generated id, and the database assigns
     * that id only when the row is inserted. So the row is inserted with a unique placeholder number first,
     * and the final number is written when the transaction is flushed or committed.
     */
    static PurchaseOrder saveNew(PurchaseOrderRepository repository, PurchaseOrder po) {
        po.setPoNumber("TMP-" + UUID.randomUUID());
        PurchaseOrder saved = repository.save(po);
        saved.setPoNumber(format(saved.getCreatedAt(), saved.getId()));
        return saved;
    }
}
