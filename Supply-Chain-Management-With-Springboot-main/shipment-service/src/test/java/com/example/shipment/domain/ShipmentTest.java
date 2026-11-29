package com.example.shipment.domain;

import com.example.common.web.ConflictException;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ShipmentTest {

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 11, 16, 9, 0);

    private Shipment newShipment() {
        return Shipment.pending("SHP-20261116-ABC123", 7L, "system", "created", T0);
    }

    @Test
    void pendingShipmentIsActiveAndHasInitialTrackingEvent() {
        Shipment s = newShipment();
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.PENDING);
        assertThat(s.getActiveOrderId()).isEqualTo(7L);
        assertThat(s.getTrackingEvents()).singleElement()
                .satisfies(e -> {
                    assertThat(e.getStatus()).isEqualTo(ShipmentStatus.PENDING);
                    assertThat(e.getRecordedBy()).isEqualTo("system");
                });
    }

    @Test
    void fullHappyPathStampsTimestampsAndAppendsEvents() {
        Shipment s = newShipment();
        s.setDeliveryAgentId("delivery");
        s.transitionTo(ShipmentStatus.ASSIGNED, null, null, "manager", T0.plusMinutes(1));
        s.transitionTo(ShipmentStatus.DISPATCHED, "WH-NORTH", null, "delivery", T0.plusMinutes(2));
        s.transitionTo(ShipmentStatus.IN_TRANSIT, "Highway", null, "delivery", T0.plusMinutes(3));
        s.transitionTo(ShipmentStatus.OUT_FOR_DELIVERY, "City", null, "delivery", T0.plusMinutes(4));
        s.transitionTo(ShipmentStatus.DELIVERED, "Door", null, "delivery", T0.plusMinutes(5));

        assertThat(s.getDispatchedAt()).isEqualTo(T0.plusMinutes(2));
        assertThat(s.getDeliveredAt()).isEqualTo(T0.plusMinutes(5));
        assertThat(s.getUpdatedAt()).isEqualTo(T0.plusMinutes(5));
        assertThat(s.getTrackingEvents()).extracting(TrackingEvent::getStatus).containsExactly(
                ShipmentStatus.PENDING, ShipmentStatus.ASSIGNED, ShipmentStatus.DISPATCHED,
                ShipmentStatus.IN_TRANSIT, ShipmentStatus.OUT_FOR_DELIVERY, ShipmentStatus.DELIVERED);
        assertThat(s.getTrackingEvents().get(2).getLocation()).isEqualTo("WH-NORTH");
        assertThat(s.getActiveOrderId()).isEqualTo(7L);
    }

    @Test
    void invalidTransitionIsAConflictAndChangesNothing() {
        Shipment s = newShipment();
        assertThatThrownBy(() -> s.transitionTo(ShipmentStatus.DELIVERED, null, null, "x", T0))
                .isInstanceOf(ConflictException.class)
                .hasMessageContaining("PENDING").hasMessageContaining("DELIVERED");
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.PENDING);
        assertThat(s.getTrackingEvents()).hasSize(1);
    }

    @Test
    void assignedRequiresADeliveryAgent() {
        Shipment s = newShipment();
        assertThatThrownBy(() -> s.transitionTo(ShipmentStatus.ASSIGNED, null, null, "x", T0))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void cancelReleasesTheActiveOrderSlot() {
        Shipment s = newShipment();
        s.transitionTo(ShipmentStatus.CANCELLED, null, "order cancelled", "system", T0);
        assertThat(s.getActiveOrderId()).isNull();
        assertThat(s.getOrderId()).isEqualTo(7L);
    }

    /** Usernames compare as in MySQL's utf8mb4_0900_ai_ci columns, where the list queries run (R-ID-case). */
    @Test
    void ownershipChecksIgnoreCase() {
        Shipment s = newShipment();
        s.setCustomerId("BOB");
        s.setDeliveryAgentId("delivery");

        assertThat(s.belongsToCustomer("bob")).isTrue();
        assertThat(s.belongsToCustomer("Bob")).isTrue();
        assertThat(s.belongsToCustomer("bob2")).isFalse();
        assertThat(s.belongsToCustomer(null)).isFalse();
        assertThat(s.isAssignedTo("DELIVERY")).isTrue();
        assertThat(s.isAssignedTo("delivery")).isTrue();
        assertThat(s.isAssignedTo("delivery2")).isFalse();
        assertThat(s.isAssignedTo(null)).isFalse();

        Shipment unassigned = newShipment();
        assertThat(unassigned.belongsToCustomer("bob")).isFalse();
        assertThat(unassigned.isAssignedTo("delivery")).isFalse();
    }

    @Test
    void failedShipmentCanBeRetried() {
        Shipment s = newShipment();
        s.setDeliveryAgentId("delivery");
        s.transitionTo(ShipmentStatus.ASSIGNED, null, null, "m", T0);
        s.transitionTo(ShipmentStatus.DISPATCHED, null, null, "d", T0);
        s.transitionTo(ShipmentStatus.FAILED, null, "nobody home", "d", T0);
        s.transitionTo(ShipmentStatus.ASSIGNED, null, "retry", "m", T0);
        assertThat(s.getStatus()).isEqualTo(ShipmentStatus.ASSIGNED);
        assertThat(s.getTrackingEvents()).extracting(TrackingEvent::getStatus)
                .endsWith(ShipmentStatus.FAILED, ShipmentStatus.ASSIGNED);
        // kept: the shipment was dispatched once, so it can no longer be cancelled (ShipmentService.cancel)
        assertThat(s.getDispatchedAt()).isEqualTo(T0);
    }
}
