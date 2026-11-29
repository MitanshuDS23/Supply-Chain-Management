package com.example.shipment.web;

import com.example.common.security.Authz;
import com.example.shipment.domain.ShipmentStatus;
import com.example.shipment.dto.AssignShipmentRequest;
import com.example.shipment.dto.CreateShipmentRequest;
import com.example.shipment.dto.ShipmentResponse;
import com.example.shipment.dto.UpdateShipmentStatusRequest;
import com.example.shipment.service.ShipmentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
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

/** REST endpoints for shipments (reached through the gateway as /api/shipments). */
@RestController
@RequestMapping("/shipments")
@Validated
@RequiredArgsConstructor
public class ShipmentController {

    /** Logistics staff, plus customers. Which shipments a caller may really see is checked in the service. */
    private static final String VIEW = Authz.LOGISTICS + " or hasRole('CUSTOMER')";

    private final ShipmentService shipmentService;

    /**
     * Creates a shipment by hand (dispatchers only). The order must be CONFIRMED, or SHIPPED without an active
     * shipment. Customer and address are taken from the order.
     */
    @PostMapping
    @PreAuthorize(Authz.WAREHOUSE)
    public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody CreateShipmentRequest request) {
        ShipmentResponse shipment = shipmentService.create(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(responseBody("Shipment " + shipment.trackingNumber() + " created", shipment));
    }

    /** All shipments, newest first. A delivery agent gets only the shipments assigned to them. */
    @GetMapping
    @PreAuthorize(Authz.LOGISTICS)
    public Page<ShipmentResponse> list(@RequestParam(required = false) ShipmentStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return shipmentService.list(status, page, size);
    }

    /** The caller's own shipments as a customer. Any logged-in user may call it; it never shows other people's. */
    @GetMapping("/my")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Page<ShipmentResponse> listMine(@RequestParam(required = false) ShipmentStatus status,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return shipmentService.listMine(status, page, size);
    }

    @GetMapping("/{id}")
    @PreAuthorize(VIEW)
    public ShipmentResponse get(@PathVariable Long id) {
        return shipmentService.get(id);
    }

    /** The order's active shipment, or its latest one when none is active. */
    @GetMapping("/order/{orderId}")
    @PreAuthorize(VIEW)
    public ShipmentResponse getByOrder(@PathVariable Long orderId) {
        return shipmentService.getByOrder(orderId);
    }

    /** Finds a shipment by its tracking number. The same callers may see it as with GET /shipments/{id}. */
    @GetMapping("/track/{trackingNumber}")
    @PreAuthorize(VIEW)
    public ShipmentResponse track(@PathVariable String trackingNumber) {
        return shipmentService.track(trackingNumber);
    }

    /** Dispatchers only. Gives the shipment to a delivery agent, or changes its agent or carrier. */
    @PutMapping("/{id}/assign")
    @PreAuthorize(Authz.WAREHOUSE)
    public Map<String, Object> assign(@PathVariable Long id, @Valid @RequestBody AssignShipmentRequest request) {
        ShipmentResponse shipment = shipmentService.assign(id, request);
        String message = "Shipment " + shipment.trackingNumber() + " assigned to " + shipment.deliveryAgentId();
        return responseBody(message, shipment);
    }

    /** Dispatchers, or the delivery agent the shipment is assigned to (checked in the service). */
    @PutMapping("/{id}/status")
    @PreAuthorize(Authz.DELIVERY)
    public Map<String, Object> updateStatus(@PathVariable Long id,
            @Valid @RequestBody UpdateShipmentStatusRequest request) {
        ShipmentResponse shipment = shipmentService.updateStatus(id, request);
        return responseBody("Shipment " + shipment.trackingNumber() + " " + shipment.status(), shipment);
    }

    /**
     * Dispatchers only. 409 if the shipment was ever dispatched, or while its order is SHIPPED/DELIVERED (dispatch
     * the shipment instead); 503 if order-service cannot be asked.
     */
    @PutMapping("/{id}/cancel")
    @PreAuthorize(Authz.WAREHOUSE)
    public Map<String, Object> cancel(@PathVariable Long id) {
        ShipmentResponse shipment = shipmentService.cancel(id);
        return responseBody("Shipment " + shipment.trackingNumber() + " cancelled", shipment);
    }

    /** The JSON answer of the endpoints that change a shipment: {message, shipment}, in this order. */
    private static Map<String, Object> responseBody(String message, ShipmentResponse shipment) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("message", message);
        body.put("shipment", shipment);
        return body;
    }
}
