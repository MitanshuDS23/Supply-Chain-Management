package com.example.notification.events;

import com.example.notification.mapping.EventNotificationMapper;
import com.example.notification.mapping.NotificationDraft;
import com.example.notification.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Listens to every platform topic. Each event is turned into notifications by {@link EventNotificationMapper}
 * and stored once, even if Kafka delivers the event again (see {@link EventKeys}).
 * An event whose data cannot be stored (constraint violation) is logged and skipped. Any other error is not
 * caught, so Kafka retries the event.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class NotificationEventListener {

    private final EventNotificationMapper mapper;
    private final NotificationService notificationService;

    @KafkaListener(topics = "${kafka.topic.product}")
    public void onProduct(@Payload ProductEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromProduct(event), topic, partition, offset);
    }

    @KafkaListener(topics = "${kafka.topic.inventory}")
    public void onInventory(@Payload InventoryEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromInventory(event), topic, partition, offset);
    }

    @KafkaListener(topics = "${kafka.topic.order}")
    public void onOrder(@Payload OrderEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromOrder(event), topic, partition, offset);
    }

    @KafkaListener(topics = "${kafka.topic.procurement}")
    public void onProcurement(@Payload ProcurementEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromProcurement(event), topic, partition, offset);
    }

    @KafkaListener(topics = "${kafka.topic.warehouse}")
    public void onWarehouse(@Payload WarehouseEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromWarehouse(event), topic, partition, offset);
    }

    @KafkaListener(topics = "${kafka.topic.shipment}")
    public void onShipment(@Payload ShipmentEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromShipment(event), topic, partition, offset);
    }

    @KafkaListener(topics = "${kafka.topic.billing}")
    public void onBilling(@Payload BillingEvent event, @Header(KafkaHeaders.RECEIVED_TOPIC) String topic,
            @Header(KafkaHeaders.RECEIVED_PARTITION) int partition, @Header(KafkaHeaders.OFFSET) long offset) {
        store(event, mapper.fromBilling(event), topic, partition, offset);
    }

    /** Saves the notifications of one event. Nothing is saved when the event needs no notification. */
    private void store(PlatformEvent event, List<NotificationDraft> drafts, String topic, int partition,
            long offset) {
        if (drafts.isEmpty()) {
            log.debug("No notification for {} event {}", topic, event.type());
            return;
        }
        String key = EventKeys.of(topic, event, partition, offset);
        try {
            notificationService.createFromEvent(key, topic, drafts);
        } catch (DataIntegrityViolationException e) {
            if (notificationService.isProcessed(key)) {
                log.info("{} event {} was already processed concurrently; skipped", topic, event.type());
            } else {
                // The data itself is the problem, so trying again would fail the same way.
                log.error("{} event {} could not be stored: {}", topic, event.type(),
                        e.getMostSpecificCause().getMessage());
            }
        }
    }
}
