package com.example.billing.service;

import com.example.billing.repository.InvoiceRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.InvalidDataAccessResourceUsageException;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OpenKeyBackfillTest {

    @Mock
    private InvoiceRepository invoiceRepository;

    @Test
    void backfillsWithTheKeyFormatOfInvoiceOpenKey() {
        when(invoiceRepository.backfillOpenKeys(":ORDER:", ":PO:", "CANCELLED")).thenReturn(3);
        new OpenKeyBackfill(invoiceRepository).run(null);
        verify(invoiceRepository).backfillOpenKeys(":ORDER:", ":PO:", "CANCELLED");
    }

    @Test
    void aFailingBackfillNeverStopsTheService() {
        when(invoiceRepository.backfillOpenKeys(":ORDER:", ":PO:", "CANCELLED"))
                .thenThrow(new InvalidDataAccessResourceUsageException("table missing"));
        assertThatCode(() -> new OpenKeyBackfill(invoiceRepository).run(null)).doesNotThrowAnyException();
    }
}
