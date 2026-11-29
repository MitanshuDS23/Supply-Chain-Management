package com.example.procurement.events;

import com.example.procurement.service.AutoReorderService;
import lombok.RequiredArgsConstructor;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Listens to the inventory-events topic. A low-stock or out-of-stock alert from inventory-service starts an
 * automatic re-order (see AutoReorderService).
 */
@Component
@RequiredArgsConstructor
public class InventoryEventListener {

    private final AutoReorderService autoReorderService;

    @KafkaListener(topics = "${kafka.topic.inventory}")
    public void on(InventoryEvent event) {
        autoReorderService.handle(event);
    }
}
