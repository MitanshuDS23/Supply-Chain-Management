package com.example.warehouse.web;

import com.example.common.security.Authz;
import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.dto.CreateTransferRequest;
import com.example.warehouse.dto.TransferResponse;
import com.example.warehouse.service.TransferService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** REST endpoints for transfers between warehouses (reached through the gateway as /api/transfers). */
@RestController
@RequestMapping("/transfers")
@RequiredArgsConstructor
public class TransferController {

    private final TransferService transferService;

    @PostMapping
    @PreAuthorize(Authz.WAREHOUSE)
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateTransferRequest request) {
        TransferResponse transfer = transferService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(body("Transfer " + transfer.transferNumber() + " requested", transfer));
    }

    @GetMapping
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<TransferResponse> list(@RequestParam(name = "status", required = false) TransferStatus status) {
        return transferService.list(status);
    }

    @GetMapping("/{id}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public TransferResponse get(@PathVariable("id") Long id) {
        return transferService.get(id);
    }

    @PutMapping("/{id}/dispatch")
    @PreAuthorize(Authz.WAREHOUSE)
    public Map<String, Object> dispatch(@PathVariable("id") Long id) {
        TransferResponse transfer = transferService.dispatch(id);
        return body("Transfer " + transfer.transferNumber() + " dispatched", transfer);
    }

    @PutMapping("/{id}/complete")
    @PreAuthorize(Authz.WAREHOUSE)
    public Map<String, Object> complete(@PathVariable("id") Long id) {
        TransferResponse transfer = transferService.complete(id);
        return body("Transfer " + transfer.transferNumber() + " completed", transfer);
    }

    @PutMapping("/{id}/cancel")
    @PreAuthorize(Authz.WAREHOUSE)
    public Map<String, Object> cancel(@PathVariable("id") Long id) {
        TransferResponse transfer = transferService.cancel(id);
        return body("Transfer " + transfer.transferNumber() + " cancelled", transfer);
    }

    private static Map<String, Object> body(String message, TransferResponse transfer) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("transfer", transfer);
        return body;
    }
}
