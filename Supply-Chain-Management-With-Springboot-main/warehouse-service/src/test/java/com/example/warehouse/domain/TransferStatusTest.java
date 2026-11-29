package com.example.warehouse.domain;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.EnumSet;
import java.util.Set;

import static com.example.warehouse.domain.TransferStatus.*;
import static org.assertj.core.api.Assertions.assertThat;

class TransferStatusTest {

    private static Set<TransferStatus> allowedFrom(TransferStatus from) {
        return switch (from) {
            case REQUESTED -> EnumSet.of(IN_TRANSIT, CANCELLED);
            case IN_TRANSIT -> EnumSet.of(COMPLETED, CANCELLED);
            case COMPLETED, CANCELLED -> EnumSet.noneOf(TransferStatus.class);
        };
    }

    @ParameterizedTest
    @EnumSource(TransferStatus.class)
    void transitionMatrixMatchesContract(TransferStatus from) {
        for (TransferStatus to : TransferStatus.values()) {
            assertThat(from.canTransitionTo(to)).as("%s -> %s", from, to).isEqualTo(allowedFrom(from).contains(to));
        }
    }

    @Test
    void openTransfersAreRequestedOrInTransit() {
        assertThat(OPEN).containsExactlyInAnyOrder(REQUESTED, IN_TRANSIT);
    }
}
