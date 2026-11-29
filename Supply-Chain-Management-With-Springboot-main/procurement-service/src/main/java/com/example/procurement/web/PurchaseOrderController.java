package com.example.procurement.web;

import com.example.common.security.Authz;
import com.example.common.web.Paging;
import com.example.procurement.domain.PurchaseOrderStatus;
import com.example.procurement.dto.CreatePurchaseOrderRequest;
import com.example.procurement.dto.OpenPurchaseOrderCount;
import com.example.procurement.dto.PurchaseOrderResponse;
import com.example.procurement.dto.PurchaseOrderSummary;
import com.example.procurement.dto.ReceiveRequest;
import com.example.procurement.dto.UpdatePurchaseOrderRequest;
import com.example.procurement.service.PurchaseOrderService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Sort;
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
import java.util.Map;

/**
 * REST endpoints for purchase orders (reached through the gateway as /api/purchase-orders). The endpoints
 * that create or change a purchase order answer {@code {message, purchaseOrder}}; the read endpoints return
 * the plain JSON.
 */
@RestController
@RequestMapping("/purchase-orders")
@RequiredArgsConstructor
public class PurchaseOrderController {

    private static final int MAX_PAGE_SIZE = 100;
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id"));

    private final PurchaseOrderService service;

    @PostMapping
    @PreAuthorize(Authz.PROCUREMENT)
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreatePurchaseOrderRequest request) {
        PurchaseOrderResponse po = service.create(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(messageAndPurchaseOrder(po, "created"));
    }

    /** A page of purchase orders, newest first. A supplier account only gets its own. */
    @GetMapping
    @PreAuthorize(Authz.PROCUREMENT_READ)
    public Page<PurchaseOrderResponse> list(@RequestParam(name = "status", required = false) PurchaseOrderStatus status,
            @RequestParam(name = "supplierId", required = false) String supplierId,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return service.list(status, supplierId, Paging.of(page, size, NEWEST_FIRST, MAX_PAGE_SIZE));
    }

    /** Number of purchase orders per status and the value that is still to be received. */
    @GetMapping("/summary")
    @PreAuthorize(Authz.PROCUREMENT_READ)
    public PurchaseOrderSummary summary() {
        return service.summary();
    }

    /**
     * For other services only: answers {@code {productId, openPurchaseOrders}}. product-service asks this
     * before it deletes a product.
     */
    @GetMapping("/open-count")
    @PreAuthorize(Authz.INTERNAL)
    public OpenPurchaseOrderCount openCount(@RequestParam("productId") Long productId) {
        return service.countOpenOrdersForProduct(productId);
    }

    @GetMapping("/{id}")
    @PreAuthorize(Authz.PROCUREMENT_READ)
    public PurchaseOrderResponse get(@PathVariable("id") Long id) {
        return service.get(id);
    }

    /** Changes a DRAFT purchase order. Only the fields that are sent are changed. */
    @PutMapping("/{id}")
    @PreAuthorize(Authz.PROCUREMENT)
    public Map<String, Object> update(@PathVariable("id") Long id,
            @Valid @RequestBody UpdatePurchaseOrderRequest request) {
        return messageAndPurchaseOrder(service.update(id, request), "updated");
    }

    @PutMapping("/{id}/submit")
    @PreAuthorize(Authz.PROCUREMENT)
    public Map<String, Object> submit(@PathVariable("id") Long id) {
        return messageAndPurchaseOrder(service.submit(id), "submitted");
    }

    /** 403 when the caller created, edited or submitted this purchase order (only an ADMIN may still approve). */
    @PutMapping("/{id}/approve")
    @PreAuthorize(Authz.MANAGEMENT)
    public Map<String, Object> approve(@PathVariable("id") Long id) {
        return messageAndPurchaseOrder(service.approve(id), "approved");
    }

    @PutMapping("/{id}/send")
    @PreAuthorize(Authz.PROCUREMENT)
    public Map<String, Object> send(@PathVariable("id") Long id) {
        return messageAndPurchaseOrder(service.send(id), "sent");
    }

    @PutMapping("/{id}/cancel")
    @PreAuthorize(Authz.PROCUREMENT)
    public Map<String, Object> cancel(@PathVariable("id") Long id) {
        return messageAndPurchaseOrder(service.cancel(id), "cancelled");
    }

    /** Books goods that arrived for a SENT or PARTIALLY_RECEIVED purchase order and adds them to the stock. */
    @PutMapping("/{id}/receive")
    @PreAuthorize(Authz.PROCUREMENT + " or " + Authz.WAREHOUSE)
    public Map<String, Object> receive(@PathVariable("id") Long id, @Valid @RequestBody ReceiveRequest request) {
        PurchaseOrderResponse po = service.receive(id, request);
        String action;
        if (po.status() == PurchaseOrderStatus.RECEIVED) {
            action = "received";
        } else {
            action = "partially received";
        }
        return messageAndPurchaseOrder(po, action);
    }

    /** Builds the answer {@code {message, purchaseOrder}}, for example "Purchase order PO-20261116-0007 created". */
    private static Map<String, Object> messageAndPurchaseOrder(PurchaseOrderResponse po, String action) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", "Purchase order " + po.poNumber() + " " + action);
        body.put("purchaseOrder", po);
        return body;
    }
}
