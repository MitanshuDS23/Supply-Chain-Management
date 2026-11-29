package com.example.springapp.consumers;

import com.example.springapp.events.InventoryEvent;
import com.example.springapp.service.InventoryAlertBuffer;
import com.example.springapp.service.InventoryAlertBuffer.InventoryAlert;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Locale;
import java.util.Set;

/** Keeps the latest LOW_STOCK_ALERT / OUT_OF_STOCK events for GET /recommendations/events. */
@Component
@Slf4j
@RequiredArgsConstructor
public class InventoryEventConsumer {

    private static final Set<String> ALERT_TYPES = Set.of("LOW_STOCK_ALERT", "OUT_OF_STOCK");

    private final InventoryAlertBuffer buffer;

    @KafkaListener(topics = "${kafka.topic.inventory-events}")
    public void on(InventoryEvent event) {
        if (event.getEventType() == null) {
            return;
        }
        String type = event.getEventType().trim().toUpperCase(Locale.ROOT);
        if (!ALERT_TYPES.contains(type)) {
            return;
        }
        InventoryAlert alert = new InventoryAlert(type, event.getProductId(), event.getProductName(),
                event.getQuantity(), event.getThreshold(), event.getChange(), event.getTransactionType(),
                event.getTimestamp(), Instant.now());
        boolean added = buffer.add(alert);
        if (added) {
            log.info("{} for product {} ({}): stock {} / reorder level {}", type, event.getProductId(),
                    event.getProductName(), event.getQuantity(), event.getThreshold());
        }
    }
}
