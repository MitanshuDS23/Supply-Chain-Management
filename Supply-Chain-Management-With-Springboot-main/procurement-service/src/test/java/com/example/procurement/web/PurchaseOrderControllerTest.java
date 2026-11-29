package com.example.procurement.web;

import com.example.common.security.JwtService;
import com.example.common.security.SecurityAutoConfiguration;
import com.example.common.web.ForbiddenException;
import com.example.common.web.GlobalExceptionHandler;
import com.example.procurement.domain.PurchaseOrderStatus;
import com.example.procurement.dto.OpenPurchaseOrderCount;
import com.example.procurement.dto.PurchaseOrderItemResponse;
import com.example.procurement.dto.PurchaseOrderResponse;
import com.example.procurement.service.PurchaseOrderService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web contract of /purchase-orders: response shapes, status codes, authorization, paging and date validation.
 * Runs the real scm-common JWT security and error handling; the service is mocked.
 */
@WebMvcTest(PurchaseOrderController.class)
@ImportAutoConfiguration({ SecurityAutoConfiguration.class, GlobalExceptionHandler.class })
class PurchaseOrderControllerTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String PO_NUMBER = "PO-20261116-0007";
    private static final String NEW_PO = "{\"supplierId\":\"SUP-1001\",\"expectedDeliveryDate\":\"%s\","
            + "\"items\":[{\"productId\":1,\"quantity\":5}]}";

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JwtService jwt;
    @MockBean
    private PurchaseOrderService service;

    private static PurchaseOrderResponse po(PurchaseOrderStatus status) {
        Instant at = Instant.parse("2026-11-16T10:00:00Z");
        return new PurchaseOrderResponse(7L, PO_NUMBER, "SUP-1001", "Fresh Farms", status, null, null,
                new BigDecimal("10.00"), false, "officer", null, at, at,
                List.of(new PurchaseOrderItemResponse(1L, 1L, "Milk", 5, 0, new BigDecimal("2.00"), new BigDecimal("10.00"))));
    }

    private ResultActions perform(MockHttpServletRequestBuilder request, String username, String... roles)
            throws Exception {
        return mvc.perform(request.header(AUTHORIZATION, "Bearer " + jwt.generateToken(username, null, List.of(roles))));
    }

    private ResultActions performAsService(MockHttpServletRequestBuilder request) throws Exception {
        String token = jwt.generateServiceToken("product-service", "procurement-service");
        return mvc.perform(request.header(AUTHORIZATION, "Bearer " + token));
    }

    private static MockHttpServletRequestBuilder json(MockHttpServletRequestBuilder request, String body) {
        return request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    // ------------------------------------------------------------------ {message, purchaseOrder}

    @Test
    void createAnswers201WithMessageAndPurchaseOrder() throws Exception {
        when(service.create(any())).thenReturn(po(PurchaseOrderStatus.DRAFT));

        perform(json(post("/purchase-orders"), NEW_PO.formatted("2099-01-15")), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.*", hasSize(2)))
                .andExpect(jsonPath("$.message").value("Purchase order " + PO_NUMBER + " created"))
                .andExpect(jsonPath("$.purchaseOrder.id").value(7))
                .andExpect(jsonPath("$.purchaseOrder.poNumber").value(PO_NUMBER))
                .andExpect(jsonPath("$.purchaseOrder.status").value("DRAFT"))
                .andExpect(jsonPath("$.purchaseOrder.items[0].productId").value(1));
    }

    @Test
    void updateAnswersMessageAndPurchaseOrder() throws Exception {
        when(service.update(eq(7L), any())).thenReturn(po(PurchaseOrderStatus.DRAFT));

        perform(json(put("/purchase-orders/7"), "{\"notes\":\"rush order\"}"), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.*", hasSize(2)))
                .andExpect(jsonPath("$.message").value("Purchase order " + PO_NUMBER + " updated"))
                .andExpect(jsonPath("$.purchaseOrder.id").value(7));
    }

    @ParameterizedTest(name = "PUT /purchase-orders/7/{0} -> \"... {2}\"")
    @CsvSource({ "submit, PENDING_APPROVAL, submitted", "approve, APPROVED, approved", "send, SENT, sent",
            "cancel, CANCELLED, cancelled" })
    void stateChangesAnswerMessageAndPurchaseOrder(String action, PurchaseOrderStatus status, String verb)
            throws Exception {
        switch (action) {
            case "submit" -> when(service.submit(7L)).thenReturn(po(status));
            case "approve" -> when(service.approve(7L)).thenReturn(po(status));
            case "send" -> when(service.send(7L)).thenReturn(po(status));
            default -> when(service.cancel(7L)).thenReturn(po(status));
        }

        perform(put("/purchase-orders/7/" + action), "manager", "MANAGER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.*", hasSize(2)))
                .andExpect(jsonPath("$.message").value("Purchase order " + PO_NUMBER + " " + verb))
                .andExpect(jsonPath("$.purchaseOrder.id").value(7))
                .andExpect(jsonPath("$.purchaseOrder.status").value(status.name()));
    }

    @ParameterizedTest(name = "receive -> {0}: \"... {1}\"")
    @CsvSource({ "PARTIALLY_RECEIVED, partially received", "RECEIVED, received" })
    void receiveAnswersMessageAndPurchaseOrder(PurchaseOrderStatus status, String verb) throws Exception {
        when(service.receive(eq(7L), any())).thenReturn(po(status));

        perform(json(put("/purchase-orders/7/receive"), "{\"items\":[{\"productId\":1,\"quantity\":5}]}"),
                "warehouse", "WAREHOUSE_STAFF")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.*", hasSize(2)))
                .andExpect(jsonPath("$.message").value("Purchase order " + PO_NUMBER + " " + verb))
                .andExpect(jsonPath("$.purchaseOrder.status").value(status.name()));
    }

    @Test
    void readByIdStillReturnsThePlainPurchaseOrder() throws Exception {
        when(service.get(7L)).thenReturn(po(PurchaseOrderStatus.SENT));

        perform(get("/purchase-orders/7"), "finance", "FINANCE")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(7))
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.message").doesNotExist());
    }

    @Test
    void segregationOfDutiesRefusalIs403() throws Exception {
        when(service.approve(7L)).thenThrow(new ForbiddenException(
                "Segregation of duties: manager submitted purchase order " + PO_NUMBER + " and cannot approve it"));

        perform(put("/purchase-orders/7/approve"), "manager", "MANAGER")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value(containsString("Segregation of duties")));
    }

    // ------------------------------------------------------------------ internal open-count

    @Test
    void openCountAnswersProductIdAndOpenPurchaseOrdersForServiceTokens() throws Exception {
        when(service.countOpenOrdersForProduct(5L)).thenReturn(new OpenPurchaseOrderCount(5L, 2));

        performAsService(get("/purchase-orders/open-count").param("productId", "5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.*", hasSize(2)))
                .andExpect(jsonPath("$.productId").value(5))
                .andExpect(jsonPath("$.openPurchaseOrders").value(2));
        verify(service, never()).get(any()); // not routed to /{id}
    }

    @Test
    void openCountIsAvailableToAdmins() throws Exception {
        when(service.countOpenOrdersForProduct(5L)).thenReturn(new OpenPurchaseOrderCount(5L, 0));

        perform(get("/purchase-orders/open-count").param("productId", "5"), "admin", "ADMIN")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openPurchaseOrders").value(0));
    }

    @ParameterizedTest
    @ValueSource(strings = { "MANAGER", "PROCUREMENT_OFFICER", "WAREHOUSE_STAFF", "SUPPLIER" })
    void openCountIsInternalOnly(String role) throws Exception {
        perform(get("/purchase-orders/open-count").param("productId", "5"), "someone", role)
                .andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    @Test
    void openCountRequiresAProductId() throws Exception {
        performAsService(get("/purchase-orders/open-count")).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    // ------------------------------------------------------------------ paging and validation

    @Test
    void listPassesTheValidatedPageNewestFirst() throws Exception {
        PageRequest expected = PageRequest.of(1, 50, Sort.by(Sort.Order.desc("createdAt"), Sort.Order.desc("id")));
        when(service.list(null, null, expected))
                .thenReturn(new PageImpl<>(List.of(po(PurchaseOrderStatus.SENT)), expected, 51));

        perform(get("/purchase-orders").param("page", "1").param("size", "50"), "manager", "MANAGER")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].id").value(7))
                .andExpect(jsonPath("$.totalElements").value(51));
    }

    @ParameterizedTest(name = "page={0} size={1} -> 400")
    @CsvSource({ "2147483647, 2", "2147483647, 500", "1073741824, 2", "-1, 20", "0, 0", "0, 101" })
    void invalidPagingIs400(String page, String size) throws Exception {
        perform(get("/purchase-orders").param("page", page).param("size", size), "manager", "MANAGER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
        verifyNoInteractions(service);
    }

    @Test
    void outOfRangeDeliveryDateOnCreateIs400WithFieldError() throws Exception {
        perform(json(post("/purchase-orders"), NEW_PO.formatted("+10000-01-01")), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.expectedDeliveryDate").value(containsString("9999")));
        verifyNoInteractions(service);
    }

    @Test
    void outOfRangeDeliveryDateOnUpdateIs400WithFieldError() throws Exception {
        perform(json(put("/purchase-orders/7"), "{\"expectedDeliveryDate\":\"+10000-01-01\"}"),
                "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.expectedDeliveryDate").value(containsString("9999")));
        verifyNoInteractions(service);
    }

    // ------------------------------------------------------------------ supplierId grammar (product-service's)

    private static String withSupplier(String supplierId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("supplierId", supplierId);
        body.put("items", List.of(Map.of("productId", 1, "quantity", 5)));
        return MAPPER.writeValueAsString(body);
    }

    @ParameterizedTest(name = "POST supplierId \"{0}\" -> 400")
    @ValueSource(strings = { "vf-50%off", "a/b", "a;b", "a\\b", ".", "..", " .. ", "a b", "a?b", "a#b", "SÜP-1" })
    void createRejectsSupplierIdsThatCannotNameASupplier(String supplierId) throws Exception {
        perform(json(post("/purchase-orders"), withSupplier(supplierId)), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.supplierId").value(
                        "supplierId may only contain letters, digits, '.', '_' and '-' and cannot be '.' or '..'"));
        verifyNoInteractions(service);
    }

    @Test
    void createRejectsASupplierIdLongerThan50() throws Exception {
        perform(json(post("/purchase-orders"), withSupplier("S".repeat(51))), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.supplierId").value("supplierId must be at most 50 characters"));
        verifyNoInteractions(service);
    }

    @ParameterizedTest(name = "POST supplierId \"{0}\" -> accepted")
    @ValueSource(strings = { "SUP-1001", " SUP-1001 ", "acme_1.x", "...", ".a" })
    void createAcceptsSupplierIdsInTheGrammar(String supplierId) throws Exception {
        when(service.create(any())).thenReturn(po(PurchaseOrderStatus.DRAFT));
        perform(json(post("/purchase-orders"), withSupplier(supplierId)), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isCreated());
        verify(service).create(any());
    }

    @ParameterizedTest(name = "PUT supplierId \"{0}\" -> 400")
    @ValueSource(strings = { "vf-50%off", "a;b", "..", "a b" })
    void updateRejectsSupplierIdsThatCannotNameASupplier(String supplierId) throws Exception {
        perform(json(put("/purchase-orders/7"), MAPPER.writeValueAsString(Map.of("supplierId", supplierId))),
                "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.supplierId").value(containsString("may only contain")));
        verifyNoInteractions(service);
    }

    @Test
    void updateStillRejectsABlankSupplierIdAndAcceptsAValidOne() throws Exception {
        perform(json(put("/purchase-orders/7"), "{\"supplierId\":\"   \"}"), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.supplierId").value("supplierId must not be blank"));
        verifyNoInteractions(service);

        when(service.update(eq(7L), any())).thenReturn(po(PurchaseOrderStatus.DRAFT));
        perform(json(put("/purchase-orders/7"), "{\"supplierId\":\" SUP-2002 \"}"), "procurement", "PROCUREMENT_OFFICER")
                .andExpect(status().isOk());
    }
}
