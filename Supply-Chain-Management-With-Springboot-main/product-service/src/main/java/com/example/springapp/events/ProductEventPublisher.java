package com.example.springapp.events;

import com.example.common.events.EventPublisher;
import com.example.springapp.models.Product;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Publishes product lifecycle events keyed by product id. Delegates to the shared
 * {@link EventPublisher}: sent after the surrounding transaction commits, never throws.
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

    /** CREATED event carrying the initial stock settings (fallback for inventory provisioning). */
    public void publishCreated(Product product, int initialStock, int reorderLevel, int maxCapacity) {
        eventPublisher.publish(topic, product.getId(),
                ProductEvent.created(product, initialStock, reorderLevel, maxCapacity));
    }
}
