package com.example.springapp.consumers;

import com.example.springapp.events.ShipmentEvent;
import com.example.springapp.service.OrdersService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Listens to the shipment-events topic and moves the order to SHIPPED or DELIVERED when its shipment gets
 * there. Receiving the same event twice is harmless (see OrdersService#applyShipmentEvent).
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ShipmentEventConsumer {

    private final OrdersService ordersService;

    @KafkaListener(topics = "${kafka.topic.shipment-events}")
    public void on(ShipmentEvent event) {
        log.debug("Received shipment event {} for order {}", event.getEventType(), event.getOrderId());
        ordersService.applyShipmentEvent(event);
    }
}
