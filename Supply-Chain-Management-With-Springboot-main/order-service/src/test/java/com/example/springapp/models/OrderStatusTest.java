package com.example.springapp.models;

import com.example.common.web.BadRequestException;
import com.example.common.web.ConflictException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderStatusTest {

    @ParameterizedTest(name = "{0} -> {1} allowed={2}")
    @CsvSource({
            "PLACED, CONFIRMED, true", "PLACED, CANCELLED, true", "PLACED, SHIPPED, false", "PLACED, DELIVERED, false",
            "CONFIRMED, SHIPPED, true", "CONFIRMED, CANCELLED, true", "CONFIRMED, PLACED, false",
            "CONFIRMED, DELIVERED, false",
            "SHIPPED, DELIVERED, true", "SHIPPED, CANCELLED, false", "SHIPPED, CONFIRMED, false",
            "DELIVERED, CANCELLED, false", "DELIVERED, SHIPPED, false",
            "CANCELLED, PLACED, false", "CANCELLED, CONFIRMED, false"
    })
    void transitionMatrix(OrderStatus from, OrderStatus to, boolean allowed) {
        assertThat(from.canTransitionTo(to)).isEqualTo(allowed);
    }

    @Test
    void orderRejectsInvalidTransitionWith409() {
        Orders order = new Orders();
        order.setId(1L);
        order.setStatus(OrderStatus.DELIVERED);
        assertThatThrownBy(() -> order.transitionTo(OrderStatus.CANCELLED))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("DELIVERED");
        assertThat(order.getStatus()).isEqualTo(OrderStatus.DELIVERED);
    }

    @Test
    void parseIsCaseInsensitive() {
        assertThat(OrderStatus.parse("placed")).isEqualTo(OrderStatus.PLACED);
        assertThat(OrderStatus.parse(" Shipped ")).isEqualTo(OrderStatus.SHIPPED);
    }

    @Test
    void parseRejectsUnknownStatusWith400() {
        assertThatThrownBy(() -> OrderStatus.parse("Accepted")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> OrderStatus.parse(null)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void onlyPlacedAndConfirmedHoldStock() {
        assertThat(OrderStatus.PLACED.holdsReservedStock()).isTrue();
        assertThat(OrderStatus.CONFIRMED.holdsReservedStock()).isTrue();
        assertThat(OrderStatus.SHIPPED.holdsReservedStock()).isFalse();
        assertThat(OrderStatus.DELIVERED.holdsReservedStock()).isFalse();
        assertThat(OrderStatus.CANCELLED.holdsReservedStock()).isFalse();
    }
}
