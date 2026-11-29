package com.example.shipment.web;

import com.example.common.security.JwtService;
import com.example.common.security.SecurityAutoConfiguration;
import com.example.common.web.ConflictException;
import com.example.common.web.ErrorResponseAutoConfiguration;
import com.example.common.web.GlobalExceptionHandler;
import com.example.common.web.ServiceUnavailableException;
import com.example.shipment.client.OrderClient;
import com.example.shipment.domain.ShipmentStatus;
import com.example.shipment.dto.ShipmentResponse;
import com.example.shipment.dto.TrackingEventResponse;
import com.example.shipment.service.ShipmentService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Through the real scm-common security: order-service reads a shipment with its SERVICE token, addressed to
 * shipment-service (P3), and the Shipment JSON keeps the field names of the contract. Also the statuses of the
 * new cancel refusals.
 */
@WebMvcTest(controllers = ShipmentController.class)
@ImportAutoConfiguration({SecurityAutoConfiguration.class, GlobalExceptionHandler.class,
        ErrorResponseAutoConfiguration.class})
class ShipmentControllerSecurityTest {

    /** docs/ARCHITECTURE.md, shipment-service: the Shipment JSON. */
    private static final List<String> SHIPMENT_FIELDS = List.of("id", "trackingNumber", "orderId", "customerId",
            "carrier", "deliveryAgentId", "originWarehouseCode", "destinationAddress", "status",
            "estimatedDeliveryDate", "dispatchedAt", "deliveredAt", "createdAt", "updatedAt", "trackingEvents");

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JwtService jwtService;
    @Autowired
    private ObjectMapper objectMapper;
    @MockBean
    private ShipmentService shipmentService;
    @MockBean
    private OrderClient orderClient; // registered by @EnableFeignClients on the application class

    private static ShipmentResponse shipment() {
        LocalDateTime t = LocalDateTime.of(2026, 11, 16, 10, 0);
        return new ShipmentResponse(5L, "SHP-20261116-ABC123", 7L, "customer", "DHL", "delivery", "WH-NORTH",
                "221B Baker Street, London", ShipmentStatus.DISPATCHED, LocalDate.of(2026, 11, 20), t.plusHours(1),
                null, t, t.plusHours(1), List.of(new TrackingEventResponse(1L, ShipmentStatus.PENDING, null,
                "Shipment created", "system", t)));
    }

    private MockHttpServletRequestBuilder withServiceToken(String audience, MockHttpServletRequestBuilder request) {
        return request.header(HttpHeaders.AUTHORIZATION,
                "Bearer " + jwtService.generateServiceToken("order-service", audience));
    }

    @Test
    void orderServiceReadsAShipmentWithItsServiceToken() throws Exception {
        when(shipmentService.get(5L)).thenReturn(shipment());

        String body = mvc.perform(withServiceToken("shipment-service", get("/shipments/5")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.orderId").value(7))
                .andExpect(jsonPath("$.status").value("DISPATCHED"))
                .andExpect(jsonPath("$.dispatchedAt").value("2026-11-16T11:00:00"))
                .andReturn().getResponse().getContentAsString();

        JsonNode json = objectMapper.readTree(body);
        List<String> fields = new ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertThat(fields).containsExactlyElementsOf(SHIPMENT_FIELDS);
    }

    @Test
    void aServiceTokenAddressedToAnotherServiceIsRefused() throws Exception {
        mvc.perform(withServiceToken("order-service", get("/shipments/5")))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(shipmentService);
    }

    @Test
    void cancelRefusalsKeepTheirStatuses() throws Exception {
        when(shipmentService.cancel(5L))
                .thenThrow(new ConflictException("Order 7 is SHIPPED; dispatch this shipment instead of cancelling it"))
                .thenThrow(new ServiceUnavailableException("order-service is unavailable; could not check order 7,"
                        + " so shipment SHP-20261116-ABC123 was not cancelled. Please retry"));
        String manager = jwtService.generateToken("manager", "manager@scm.local", List.of("MANAGER"));

        mvc.perform(put("/shipments/5/cancel").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Order 7 is SHIPPED; dispatch this shipment instead of"
                        + " cancelling it"));
        mvc.perform(put("/shipments/5/cancel").header(HttpHeaders.AUTHORIZATION, "Bearer " + manager))
                .andExpect(status().isServiceUnavailable());
    }
}
