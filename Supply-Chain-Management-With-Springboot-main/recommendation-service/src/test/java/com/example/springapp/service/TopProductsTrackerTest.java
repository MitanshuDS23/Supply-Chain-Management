package com.example.springapp.service;

import com.example.springapp.dto.TopProduct;
import com.example.springapp.service.TopProductsTracker.Line;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TopProductsTrackerTest {

    private final TopProductsTracker tracker = new TopProductsTracker();

    @Test
    void createdOrdersAddUnitsAndAreCountedOnce() {
        tracker.orderCreated(1L, List.of(new Line(10L, "Milk", 2), new Line(11L, "Bread", 1)));
        tracker.orderCreated(1L, List.of(new Line(10L, "Milk", 2)));
        tracker.orderCreated(2L, List.of(new Line(10L, "Milk", 3)));

        assertThat(tracker.top(10)).containsExactly(new TopProduct(10L, "Milk", 5), new TopProduct(11L, "Bread", 1));
    }

    @Test
    void cancelledOrdersSubtractExactlyWhatWasCountedOnce() {
        tracker.orderCreated(1L, List.of(new Line(10L, "Milk", 2), new Line(11L, "Bread", 1)));
        tracker.orderCreated(2L, List.of(new Line(10L, "Milk", 3)));

        tracker.orderCancelled(1L);
        tracker.orderCancelled(1L);

        assertThat(tracker.top(10)).containsExactly(new TopProduct(10L, "Milk", 3));
    }

    @Test
    void cancellationOfUnknownOrderChangesNothingAndBlocksLateCreate() {
        tracker.orderCreated(1L, List.of(new Line(10L, "Milk", 4)));
        tracker.orderCancelled(99L);
        tracker.orderCreated(99L, List.of(new Line(10L, "Milk", 7)));

        assertThat(tracker.top(10)).containsExactly(new TopProduct(10L, "Milk", 4));
    }

    @Test
    void topIsSortedAndLimited() {
        tracker.orderCreated(1L, List.of(new Line(1L, "A", 1), new Line(2L, "B", 5), new Line(3L, "C", 3)));

        assertThat(tracker.top(2)).extracting(TopProduct::productId).containsExactly(2L, 3L);
    }

    @Test
    void invalidLinesAreIgnoredAndResetClearsEverything() {
        tracker.orderCreated(1L, List.of(new Line(null, "X", 3), new Line(5L, "Y", 0), new Line(6L, "Z", 2)));
        assertThat(tracker.top(10)).containsExactly(new TopProduct(6L, "Z", 2));

        tracker.reset();
        assertThat(tracker.top(10)).isEmpty();
        tracker.orderCreated(1L, List.of(new Line(6L, "Z", 2)));
        assertThat(tracker.top(10)).containsExactly(new TopProduct(6L, "Z", 2));
    }
}
