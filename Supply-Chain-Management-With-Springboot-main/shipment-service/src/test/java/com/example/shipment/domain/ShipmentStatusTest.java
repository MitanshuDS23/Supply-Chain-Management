package com.example.shipment.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static com.example.shipment.domain.ShipmentStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class ShipmentStatusTest {

    /** The contract's transition table, written out independently of the enum. */
    private static final Map<ShipmentStatus, Set<ShipmentStatus>> EXPECTED = new EnumMap<>(ShipmentStatus.class);

    static {
        EXPECTED.put(PENDING, EnumSet.of(ASSIGNED, CANCELLED));
        EXPECTED.put(ASSIGNED, EnumSet.of(DISPATCHED, CANCELLED));
        EXPECTED.put(DISPATCHED, EnumSet.of(IN_TRANSIT, FAILED));
        EXPECTED.put(IN_TRANSIT, EnumSet.of(OUT_FOR_DELIVERY, FAILED));
        EXPECTED.put(OUT_FOR_DELIVERY, EnumSet.of(DELIVERED, FAILED));
        EXPECTED.put(FAILED, EnumSet.of(ASSIGNED));
        EXPECTED.put(DELIVERED, EnumSet.noneOf(ShipmentStatus.class));
        EXPECTED.put(CANCELLED, EnumSet.noneOf(ShipmentStatus.class));
    }

    @ParameterizedTest
    @EnumSource(ShipmentStatus.class)
    void everyPairFollowsTheTransitionTable(ShipmentStatus from) {
        for (ShipmentStatus to : ShipmentStatus.values()) {
            assertThat(from.canTransitionTo(to))
                    .as("%s -> %s", from, to)
                    .isEqualTo(EXPECTED.get(from).contains(to));
        }
    }

    @Test
    void cancellationOnlyBeforeDispatch() {
        assertThat(EnumSet.allOf(ShipmentStatus.class).stream().filter(s -> s.canTransitionTo(CANCELLED)))
                .containsExactlyInAnyOrder(PENDING, ASSIGNED);
    }

    @Test
    void failureOnlyWhileOnTheRoadAndRetryGoesBackToAssigned() {
        assertThat(EnumSet.allOf(ShipmentStatus.class).stream().filter(s -> s.canTransitionTo(FAILED)))
                .containsExactlyInAnyOrder(DISPATCHED, IN_TRANSIT, OUT_FOR_DELIVERY);
        assertThat(FAILED.allowedTransitions()).containsExactly(ASSIGNED);
    }

    @Test
    void terminalStatesAndNullTarget() {
        assertThat(DELIVERED.isTerminal()).isTrue();
        assertThat(CANCELLED.isTerminal()).isTrue();
        assertThat(FAILED.isTerminal()).isFalse();
        assertThat(PENDING.canTransitionTo(null)).isFalse();
    }
}
