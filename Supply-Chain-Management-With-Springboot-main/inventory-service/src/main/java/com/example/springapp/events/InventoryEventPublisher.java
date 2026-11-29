package com.example.springapp.events;

import com.example.common.events.EventPublisher;
import com.example.springapp.models.Inventory;
import com.example.springapp.models.TransactionType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Publishes inventory events to Kafka, with the product id as the key. It uses the shared {@link EventPublisher}:
 * an event is sent only after the stock change has committed, and a Kafka problem never fails the stock change.
 */
@Component
@Slf4j
public class InventoryEventPublisher {

    private final EventPublisher eventPublisher;
    private final String topic;

    public InventoryEventPublisher(EventPublisher eventPublisher,
            @Value("${kafka.topic.inventory-events}") String topic) {
        this.eventPublisher = eventPublisher;
        this.topic = topic;
    }

    public void publish(InventoryEvent.EventType type, Inventory inventory, int change, TransactionType transactionType) {
        InventoryEvent event = InventoryEvent.of(type, inventory, change, transactionType);
        // The alerts (LOW_STOCK_ALERT, OUT_OF_STOCK) are also written to the log; plain stock updates are not.
        if (type != InventoryEvent.EventType.STOCK_UPDATED) {
            log.info("{} for product {} (stock {}, reorder level {})", type, inventory.getProductId(),
                    inventory.getCurrentStock(), inventory.getReorderLevel());
        }
        eventPublisher.publish(topic, inventory.getProductId(), event);
    }
}
