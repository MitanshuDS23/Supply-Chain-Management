package com.example.springapp.service;

import com.example.springapp.service.InventoryAlertBuffer.InventoryAlert;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class InventoryAlertBufferTest {

    private final InventoryAlertBuffer buffer = new InventoryAlertBuffer();

    @Test
    void keepsOnlyTheNewest100NewestFirst() {
        for (int i = 0; i < 150; i++) {
            buffer.add(alert(i));
        }
        List<InventoryAlert> recent = buffer.recent();
        assertThat(recent).hasSize(InventoryAlertBuffer.CAPACITY);
        assertThat(recent.get(0).quantity()).isEqualTo(149);
        assertThat(recent.get(99).quantity()).isEqualTo(50);
    }

    @Test
    void redeliveredEventIsStoredOnce() {
        assertThat(buffer.add(alert(1))).isTrue();
        assertThat(buffer.add(alert(1))).isFalse();
        assertThat(buffer.recent()).hasSize(1);
    }

    @Test
    void concurrentWritersStayBounded() throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        for (int i = 0; i < 2_000; i++) {
            int n = i;
            pool.submit(() -> buffer.add(alert(n)));
        }
        pool.shutdown();
        assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        assertThat(buffer.recent()).hasSize(InventoryAlertBuffer.CAPACITY);
    }

    private static InventoryAlert alert(int quantity) {
        return new InventoryAlert("LOW_STOCK_ALERT", 1L, "Milk", quantity, 10, -1, "SALE",
                "2026-11-16T10:00:00Z", Instant.now());
    }
}
