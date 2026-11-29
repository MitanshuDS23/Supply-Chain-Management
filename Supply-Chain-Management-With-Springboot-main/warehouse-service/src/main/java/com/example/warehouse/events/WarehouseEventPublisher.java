package com.example.warehouse.events;

import com.example.common.events.EventPublisher;
import com.example.warehouse.domain.StockTransfer;
import com.example.warehouse.domain.Warehouse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;

/** Builds warehouse-events; they are sent only after the surrounding transaction commits. */
@Component
public class WarehouseEventPublisher {

    private final EventPublisher eventPublisher;
    private final String topic;

    public WarehouseEventPublisher(EventPublisher eventPublisher,
            @Value("${kafka.topic.warehouse:warehouse-events}") String topic) {
        this.eventPublisher = eventPublisher;
        this.topic = topic;
    }

    public void transfer(WarehouseEventType type, StockTransfer transfer, Warehouse warehouse, String message) {
        // keyed by transfer so a transfer's lifecycle events stay ordered on one partition
        WarehouseEvent event = new WarehouseEvent(type, warehouse.getId(), warehouse.getCode(), transfer.getId(),
                transfer.getProductId(), transfer.getQuantity(), message, Instant.now());
        eventPublisher.publish(topic, transfer.getTransferNumber(), event);
    }

    public void capacityWarning(Warehouse warehouse, long used, BigDecimal utilizationPercent) {
        String message = "Warehouse " + warehouse.getCode() + " is at " + utilizationPercent.toPlainString()
                + "% of capacity (" + used + "/" + warehouse.getCapacity() + " units)";
        eventPublisher.publish(topic, warehouse.getCode(), new WarehouseEvent(WarehouseEventType.CAPACITY_WARNING,
                warehouse.getId(), warehouse.getCode(), null, null, null, message, Instant.now()));
    }
}
