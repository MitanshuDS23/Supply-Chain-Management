package com.example.springapp.events;

import com.example.common.events.EventPublisher;
import com.example.springapp.models.Product;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends product events to Kafka (the product id is the message key) through the shared EventPublisher of
 * scm-common, which waits for the commit of a running transaction and never throws.
 */
@Component
public class ProductEventPublisher {

    private final EventPublisher eventPublisher;
    private final String topic;

    public ProductEventPublisher(EventPublisher eventPublisher,
            @Value("${kafka.topic.product-events}") String topic) {
        this.eventPublisher = eventPublisher;
        this.topic = topic;
    }

    public void publish(ProductEvent.EventType type, Product product) {
        eventPublisher.publish(topic, product.getId(), ProductEvent.of(type, product));
    }

    public void publishCreated(Product product, int initialStock, int reorderLevel, int maxCapacity) {
        eventPublisher.publish(topic, product.getId(),
                ProductEvent.created(product, initialStock, reorderLevel, maxCapacity));
    }
}
