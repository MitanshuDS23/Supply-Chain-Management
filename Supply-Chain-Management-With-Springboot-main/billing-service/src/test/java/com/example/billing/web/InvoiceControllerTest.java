package com.example.billing.web;

import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.InvoiceType;
import com.example.billing.dto.CreateInvoiceRequest;
import com.example.billing.dto.InvoiceResponse;
import com.example.billing.service.InvoiceService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class InvoiceControllerTest {

    @Mock
    private InvoiceService invoiceService;
    @InjectMocks
    private InvoiceController controller;

    private static InvoiceResponse invoice(InvoiceStatus status) {
        BigDecimal amount = new BigDecimal("118.00");
        return new InvoiceResponse(30L, "INV-20261116-00030", InvoiceType.SALES, null, null, "ct-party", status,
                new BigDecimal("100.00"), new BigDecimal("0.18"), new BigDecimal("18.00"), amount,
                BigDecimal.ZERO.setScale(2), amount, LocalDate.of(2026, 11, 16), LocalDate.of(2027, 1, 1), "ct", null);
    }

    @Test
    void createReturns201WithMessageAndInvoice() throws Exception {
        CreateInvoiceRequest request = new CreateInvoiceRequest(InvoiceType.SALES, "ct-party", new BigDecimal("100"),
                null, null, new BigDecimal("0.18"), LocalDate.of(2027, 1, 1), "ct");
        InvoiceResponse created = invoice(InvoiceStatus.ISSUED);
        when(invoiceService.create(request)).thenReturn(created);

        Map<String, Object> body = controller.create(request);

        assertThat(body).containsExactly(Map.entry("message", "Invoice INV-20261116-00030 created"),
                Map.entry("invoice", created));
        assertThat(InvoiceController.class.getMethod("create", CreateInvoiceRequest.class)
                .getAnnotation(ResponseStatus.class).value()).isEqualTo(HttpStatus.CREATED);
    }

    @Test
    void cancelReturnsMessageAndInvoice() {
        InvoiceResponse cancelled = invoice(InvoiceStatus.CANCELLED);
        when(invoiceService.cancel(30L)).thenReturn(cancelled);

        assertThat(controller.cancel(30L)).containsExactly(
                Map.entry("message", "Invoice INV-20261116-00030 cancelled"), Map.entry("invoice", cancelled));
    }
}
