package com.example.warehouse;

import com.example.common.security.AuthUser;
import com.example.warehouse.domain.StockTransfer;
import com.example.warehouse.domain.TransferStatus;
import com.example.warehouse.domain.Warehouse;
import com.example.warehouse.domain.WarehouseStock;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Instant;
import java.util.Arrays;

public final class TestSupport {

    private TestSupport() {
    }

    public static void authenticate(String username, String... roles) {
        var authorities = Arrays.stream(roles).map(r -> new SimpleGrantedAuthority("ROLE_" + r)).toList();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new AuthUser(username, null, Arrays.asList(roles)), "test-token", authorities));
    }

    public static Warehouse warehouse(long id, String code, int capacity, boolean active) {
        Warehouse w = new Warehouse();
        w.setId(id);
        w.setCode(code);
        w.setName(code);
        w.setCapacity(capacity);
        w.setActive(active);
        w.setCreatedAt(Instant.parse("2026-11-16T09:00:00Z"));
        return w;
    }

    public static WarehouseStock stock(long warehouseId, long productId, int quantity) {
        WarehouseStock s = new WarehouseStock(warehouseId, productId, "Product " + productId);
        s.setId(100 + productId);
        s.setQuantity(quantity);
        return s;
    }

    public static StockTransfer transfer(long id, TransferStatus status, long source, long destination, long productId,
            int quantity) {
        StockTransfer t = new StockTransfer();
        t.setId(id);
        t.setTransferNumber(String.format("TR-20261116-%04d", id));
        t.setSourceWarehouseId(source);
        t.setDestinationWarehouseId(destination);
        t.setProductId(productId);
        t.setProductName("Product " + productId);
        t.setQuantity(quantity);
        t.setStatus(status);
        t.setRequestedBy("warehouse");
        t.setCreatedAt(Instant.parse("2026-11-16T09:00:00Z"));
        return t;
    }
}
