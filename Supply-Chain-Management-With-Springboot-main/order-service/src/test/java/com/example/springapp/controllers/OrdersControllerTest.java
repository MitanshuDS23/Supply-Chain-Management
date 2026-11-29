package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.OrderResponse;
import com.example.springapp.models.OrderStatus;
import com.example.springapp.service.OrdersService;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PutMapping;

import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrdersControllerTest {

    private final OrdersService service = mock(OrdersService.class);
    private final OrdersController controller = new OrdersController(service);

    @Test
    void shipGateIsAnInternalPutEndpoint() throws Exception {
        Method ship = OrdersController.class.getMethod("shipOrder", Long.class, String.class);

        assertThat(ship.getAnnotation(PutMapping.class).value()).containsExactly("/{id}/ship");
        assertThat(ship.getAnnotation(PreAuthorize.class).value()).isEqualTo(Authz.INTERNAL);
    }

    @Test
    void shipGateAnswersWithMessageAndOrder() {
        OrderResponse shipped = order(7L, OrderStatus.SHIPPED);
        OrderResponse delivered = order(8L, OrderStatus.DELIVERED);
        when(service.shipOrder(7L, null)).thenReturn(shipped);
        when(service.shipOrder(8L, null)).thenReturn(delivered);

        Map<String, Object> first = controller.shipOrder(7L, null);
        Map<String, Object> second = controller.shipOrder(8L, null);

        assertThat(first.keySet()).containsExactly("message", "order");
        assertThat(first).containsEntry("message", "Order 7 shipped").containsEntry("order", shipped);
        assertThat(second).containsEntry("message", "Order 8 is already DELIVERED").containsEntry("order", delivered);
    }

    private static OrderResponse order(Long id, OrderStatus status) {
        return new OrderResponse(id, "alice", null, null, status, Instant.now(), BigDecimal.TEN, "1 Main St", null,
                List.of());
    }
}
