package com.example.procurement.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.math.BigDecimal;
import java.util.EnumSet;
import java.util.Set;

import static com.example.procurement.domain.PurchaseOrderStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class PurchaseOrderStatusTest {

    private static Set<PurchaseOrderStatus> allowedFrom(PurchaseOrderStatus from) {
        return switch (from) {
            case DRAFT -> EnumSet.of(PENDING_APPROVAL, CANCELLED);
            case PENDING_APPROVAL -> EnumSet.of(APPROVED, CANCELLED);
            case APPROVED -> EnumSet.of(SENT, CANCELLED);
            case SENT -> EnumSet.of(PARTIALLY_RECEIVED, RECEIVED, CANCELLED);
            case PARTIALLY_RECEIVED -> EnumSet.of(PARTIALLY_RECEIVED, RECEIVED);
            case RECEIVED, CANCELLED -> EnumSet.noneOf(PurchaseOrderStatus.class);
        };
    }

    @ParameterizedTest
    @EnumSource(PurchaseOrderStatus.class)
    void transitionMatrixMatchesContract(PurchaseOrderStatus from) {
        for (PurchaseOrderStatus to : PurchaseOrderStatus.values()) {
            assertThat(from.canTransitionTo(to))
                    .as("%s -> %s", from, to)
                    .isEqualTo(allowedFrom(from).contains(to));
        }
    }

    @Test
    void cannotCancelOnceGoodsWereReceived() {
        assertThat(PARTIALLY_RECEIVED.canTransitionTo(CANCELLED)).isFalse();
        assertThat(RECEIVED.canTransitionTo(CANCELLED)).isFalse();
    }

    @Test
    void onlySentOrPartiallyReceivedOrdersAreReceivable() {
        assertThat(EnumSet.allOf(PurchaseOrderStatus.class).stream().filter(PurchaseOrderStatus::isReceivable))
                .containsExactlyInAnyOrder(SENT, PARTIALLY_RECEIVED);
    }

    @Test
    void openMeansNotReceivedOrCancelled() {
        assertThat(EnumSet.allOf(PurchaseOrderStatus.class).stream().filter(PurchaseOrderStatus::isOpen))
                .containsExactlyInAnyOrder(DRAFT, PENDING_APPROVAL, APPROVED, SENT, PARTIALLY_RECEIVED);
    }

    @Test
    void lineAndOrderTotalsUseTwoDecimalMoney() {
        PurchaseOrder po = new PurchaseOrder();
        po.addItem(new PurchaseOrderItem(1L, "Milk", 3, new BigDecimal("2.333")));
        po.addItem(new PurchaseOrderItem(2L, "Bread", 2, new BigDecimal("1.5")));
        po.recalculateTotal();
        assertThat(po.getItems().get(0).getLineTotal()).isEqualByComparingTo("6.99");
        assertThat(po.getItems().get(1).getUnitCost()).isEqualTo(new BigDecimal("1.50"));
        assertThat(po.getTotalAmount()).isEqualTo(new BigDecimal("9.99"));
    }
}
