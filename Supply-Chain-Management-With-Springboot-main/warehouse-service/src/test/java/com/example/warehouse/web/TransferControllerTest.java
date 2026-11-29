package com.example.warehouse.web;

import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.dto.CreateTransferRequest;
import com.example.warehouse.dto.TransferResponse;
import com.example.warehouse.service.TransferService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** CC-3: transfer create/dispatch/complete/cancel answer {message, transfer}. */
@ExtendWith(MockitoExtension.class)
class TransferControllerTest {

    private static final String NUMBER = "TR-20261116-0007";

    @Mock
    private TransferService transferService;

    private TransferController controller;

    @BeforeEach
    void setUp() {
        controller = new TransferController(transferService);
    }

    private static TransferResponse transfer(TransferStatus status) {
        return new TransferResponse(7L, NUMBER, 1L, 2L, 29L, "Milk", 10, status, "warehouse", "ct",
                Instant.parse("2026-11-16T09:00:00Z"), null, null);
    }

    @Test
    void createReturns201WithMessageAndTransfer() {
        TransferResponse t = transfer(TransferStatus.REQUESTED);
        when(transferService.create(any())).thenReturn(t);

        ResponseEntity<Map<String, Object>> r = controller.create(new CreateTransferRequest(1L, 2L, 29L, 10, "ct"));

        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(r.getBody()).containsExactly(entry("message", "Transfer " + NUMBER + " requested"),
                entry("transfer", t));
    }

    @Test
    void dispatchReturnsMessageAndTransfer() {
        TransferResponse t = transfer(TransferStatus.IN_TRANSIT);
        when(transferService.dispatch(7L)).thenReturn(t);

        assertThat(controller.dispatch(7L))
                .containsExactly(entry("message", "Transfer " + NUMBER + " dispatched"), entry("transfer", t));
    }

    @Test
    void completeReturnsMessageAndTransfer() {
        TransferResponse t = transfer(TransferStatus.COMPLETED);
        when(transferService.complete(7L)).thenReturn(t);

        assertThat(controller.complete(7L))
                .containsExactly(entry("message", "Transfer " + NUMBER + " completed"), entry("transfer", t));
    }

    @Test
    void cancelReturnsMessageAndTransfer() {
        TransferResponse t = transfer(TransferStatus.CANCELLED);
        when(transferService.cancel(7L)).thenReturn(t);

        assertThat(controller.cancel(7L))
                .containsExactly(entry("message", "Transfer " + NUMBER + " cancelled"), entry("transfer", t));
    }
}
