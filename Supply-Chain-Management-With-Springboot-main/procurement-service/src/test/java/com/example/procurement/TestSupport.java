package com.example.procurement;

import com.example.common.security.AuthUser;
import com.example.procurement.domain.PurchaseOrder;
import com.example.procurement.domain.PurchaseOrderItem;
import com.example.procurement.domain.PurchaseOrderStatus;
import feign.FeignException;
import feign.Request;
import feign.Response;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class TestSupport {

    private TestSupport() {
    }

    public static void authenticate(String username, String... roles) {
        authenticate(new AuthUser(username, null, Arrays.asList(roles)));
    }

    /** A SUPPLIER account; {@code supplierId} is the linked supplier (JWT claim), null for an unlinked account. */
    public static void authenticateSupplier(String username, String supplierId) {
        authenticate(new AuthUser(username, null, List.of("SUPPLIER"), supplierId));
    }

    private static void authenticate(AuthUser user) {
        var authorities = user.roles().stream().map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext()
                .setAuthentication(new UsernamePasswordAuthenticationToken(user, "test-token", authorities));
    }

    public static void clearAuthentication() {
        SecurityContextHolder.clearContext();
    }

    public static FeignException feignError(int status, String body) {
        Request request = Request.create(Request.HttpMethod.PUT, "http://test/x", Map.of(), null,
                StandardCharsets.UTF_8, null);
        Response response = Response.builder().status(status).reason("status " + status).request(request)
                .headers(Map.of()).body(body, StandardCharsets.UTF_8).build();
        return FeignException.errorStatus("Client#call()", response);
    }

    public static PurchaseOrder purchaseOrder(long id, PurchaseOrderStatus status, String createdBy,
            List<PurchaseOrderItem> items) {
        PurchaseOrder po = new PurchaseOrder();
        po.setId(id);
        po.setPoNumber(String.format("PO-20261116-%04d", id));
        po.setSupplierId("SUP-1001");
        po.setSupplierName("Fresh Farms");
        po.setStatus(status);
        po.setCreatedBy(createdBy);
        po.setCreatedAt(Instant.parse("2026-11-16T10:00:00Z"));
        items.forEach(po::addItem);
        po.recalculateTotal();
        return po;
    }

    public static PurchaseOrderItem item(long productId, int quantity, int received, String unitCost) {
        PurchaseOrderItem item = new PurchaseOrderItem(productId, "Product " + productId, quantity, new BigDecimal(unitCost));
        item.setReceivedQuantity(received);
        return item;
    }
}
