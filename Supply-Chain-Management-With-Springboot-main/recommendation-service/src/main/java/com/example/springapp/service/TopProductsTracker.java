package com.example.springapp.service;

import com.example.springapp.dto.TopProduct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts, in memory, how many units of each product were ordered: the units of created orders minus the
 * units of cancelled orders.
 *
 * <p>Kafka may deliver the same event twice, so every order is counted at most once and cancelled at most
 * once. The last {@link #MAX_TRACKED_ORDERS} order ids are remembered for that; a cancellation of an older
 * order is ignored. The methods that change the counts are {@code synchronized}; reading only touches the
 * {@link ConcurrentHashMap}.
 */
@Component
@Slf4j
public class TopProductsTracker {

    static final int MAX_TRACKED_ORDERS = 50_000;

    /** One line of an order. */
    public record Line(Long productId, String productName, int quantity) {
    }

    /** The running total of one product. */
    private record Tally(String productName, long units) {
    }

    /** {@code lines == null} marks an order that was cancelled before (or without) being counted. */
    private record TrackedOrder(List<Line> lines, boolean cancelled) {
    }

    /** productId -> units ordered so far. */
    private final ConcurrentHashMap<Long, Tally> tallies = new ConcurrentHashMap<>();

    /** orderId -> what was counted for it. The oldest entry is dropped once the map is full. */
    private final Map<Long, TrackedOrder> orders = new LinkedHashMap<>(1024, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Long, TrackedOrder> eldest) {
            return size() > MAX_TRACKED_ORDERS;
        }
    };

    public synchronized void orderCreated(Long orderId, List<Line> lines) {
        if (orderId == null || orders.containsKey(orderId)) {
            log.debug("Order {} already counted (or has no id); ignoring CREATED", orderId);
            return;
        }
        List<Line> validLines = new ArrayList<>();
        if (lines != null) {
            for (Line line : lines) {
                if (line.productId() != null && line.quantity() > 0) {
                    validLines.add(line);
                }
            }
        }
        orders.put(orderId, new TrackedOrder(List.copyOf(validLines), false));
        for (Line line : validLines) {
            addUnits(line);
        }
    }

    private void addUnits(Line line) {
        Tally current = tallies.get(line.productId());
        if (current == null) {
            tallies.put(line.productId(), new Tally(line.productName(), line.quantity()));
            return;
        }
        // Keep the newest product name we know.
        String productName = line.productName() != null ? line.productName() : current.productName();
        tallies.put(line.productId(), new Tally(productName, current.units() + line.quantity()));
    }

    public synchronized void orderCancelled(Long orderId) {
        if (orderId == null) {
            return;
        }
        TrackedOrder tracked = orders.get(orderId);
        if (tracked == null) {
            orders.put(orderId, new TrackedOrder(null, true));
            log.debug("CANCELLED for order {} that was never counted; remembered so a late CREATED is ignored",
                    orderId);
            return;
        }
        if (tracked.cancelled()) {
            return;
        }
        orders.put(orderId, new TrackedOrder(tracked.lines(), true));
        for (Line line : tracked.lines()) {
            removeUnits(line);
        }
    }

    private void removeUnits(Line line) {
        Tally current = tallies.get(line.productId());
        if (current == null) {
            return;
        }
        long units = Math.max(0, current.units() - line.quantity());
        if (units == 0) {
            tallies.remove(line.productId());
        } else {
            tallies.put(line.productId(), new Tally(current.productName(), units));
        }
    }

    /** Most ordered products first (ties by productId). */
    public List<TopProduct> top(int limit) {
        List<TopProduct> products = new ArrayList<>();
        for (Map.Entry<Long, Tally> entry : tallies.entrySet()) {
            Tally tally = entry.getValue();
            if (tally.units() > 0) {
                products.add(new TopProduct(entry.getKey(), tally.productName(), tally.units()));
            }
        }
        products.sort(Comparator.comparingLong(TopProduct::unitsOrdered).reversed()
                .thenComparing(TopProduct::productId));
        return products.stream().limit(limit).toList();
    }

    /** Forgets everything; used before the order-events topic is replayed from the beginning. */
    public synchronized void reset() {
        orders.clear();
        tallies.clear();
    }
}
