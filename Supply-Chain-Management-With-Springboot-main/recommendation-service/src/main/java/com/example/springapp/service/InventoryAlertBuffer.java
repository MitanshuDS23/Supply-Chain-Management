package com.example.springapp.service;

import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Objects;

/** Thread-safe ring buffer of the most recent low-stock / out-of-stock inventory events (newest first). */
@Component
public class InventoryAlertBuffer {

    public static final int CAPACITY = 100;

    public record InventoryAlert(String eventType, Long productId, String productName, Integer quantity,
            Integer threshold, Integer change, String transactionType, String timestamp, Instant receivedAt) {

        /** Same event regardless of when it was received (used to drop Kafka redeliveries). */
        boolean sameEventAs(InventoryAlert o) {
            return Objects.equals(eventType, o.eventType) && Objects.equals(productId, o.productId)
                    && Objects.equals(quantity, o.quantity) && Objects.equals(threshold, o.threshold)
                    && Objects.equals(change, o.change) && Objects.equals(timestamp, o.timestamp);
        }
    }

    private final Deque<InventoryAlert> alerts = new ArrayDeque<>(CAPACITY + 1);

    /** @return false if the same event is already buffered (redelivery) */
    public synchronized boolean add(InventoryAlert alert) {
        if (alerts.stream().anyMatch(a -> a.sameEventAs(alert))) {
            return false;
        }
        alerts.addFirst(alert);
        while (alerts.size() > CAPACITY) {
            alerts.removeLast();
        }
        return true;
    }

    public synchronized List<InventoryAlert> recent() {
        return List.copyOf(alerts);
    }
}
