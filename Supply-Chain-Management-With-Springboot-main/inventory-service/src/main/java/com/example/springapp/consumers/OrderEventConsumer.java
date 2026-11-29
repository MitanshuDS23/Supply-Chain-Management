package com.example.springapp.consumers;

import com.example.springapp.events.OrderEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Only writes order events to the log. order-service already reserves and releases stock itself through the
 * REST API (with row locks and its own undo), so changing stock here as well would count every order twice.
 */
@Component
@Slf4j
public class OrderEventConsumer {

    @KafkaListener(topics = "${kafka.topic.order-events}")
    public void on(OrderEvent event) {
        if (event == null) {
            return;
        }
        log.info("Order event {} for order {} (status {}, customer {}, {} item(s), total {})", event.eventType(),
                event.orderId(), event.status(), event.customerId(), event.itemCount(), event.totalAmount());
    }
}
