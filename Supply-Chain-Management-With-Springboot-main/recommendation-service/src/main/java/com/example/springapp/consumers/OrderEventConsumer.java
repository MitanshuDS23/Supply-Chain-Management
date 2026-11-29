package com.example.springapp.consumers;

import com.example.springapp.events.OrderEvent;
import com.example.springapp.service.TopProductsTracker;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.kafka.common.TopicPartition;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.listener.ConsumerSeekAware;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Counts product popularity from order-events: a CREATED order adds its units, a CANCELLED order removes them.
 *
 * <p>The counts live in memory only. So every time Kafka assigns the topic to this service (at start-up or
 * after a rebalance) the counts are cleared and the topic is read again from the beginning. Events that arrive
 * twice are ignored by the tracker. This assumes a single recommendation-service instance.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class OrderEventConsumer implements ConsumerSeekAware {

    private final TopProductsTracker tracker;

    @Override
    public void onPartitionsAssigned(Map<TopicPartition, Long> assignments, ConsumerSeekCallback callback) {
        if (!assignments.isEmpty()) {
            log.info("Rebuilding product popularity from the beginning of {}", assignments.keySet());
            tracker.reset();
            callback.seekToBeginning(assignments.keySet());
        }
    }

    @KafkaListener(topics = "${kafka.topic.order-events}")
    public void on(OrderEvent event) {
        if (event.getEventType() == null || event.getOrderId() == null) {
            return;
        }
        String type = event.getEventType().trim().toUpperCase(Locale.ROOT);
        if (type.equals("CREATED")) {
            tracker.orderCreated(event.getOrderId(), lines(event));
        } else if (type.equals("CANCELLED")) {
            tracker.orderCancelled(event.getOrderId());
        } else {
            log.trace("Order {} event {} does not affect popularity", event.getOrderId(), event.getEventType());
        }
    }

    /** The order's lines that have a product and a quantity. */
    private static List<TopProductsTracker.Line> lines(OrderEvent event) {
        if (event.getItems() == null) {
            return List.of();
        }
        List<TopProductsTracker.Line> lines = new ArrayList<>();
        for (OrderEvent.Item item : event.getItems()) {
            if (item != null && item.getProductId() != null && item.getQuantity() != null) {
                lines.add(new TopProductsTracker.Line(item.getProductId(), item.getProductName(), item.getQuantity()));
            }
        }
        return List.copyOf(lines);
    }
}
