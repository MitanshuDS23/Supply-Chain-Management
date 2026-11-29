package com.example.springapp.consumers;

import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.ProductSummary;
import com.example.springapp.events.ProductEvent;
import com.example.springapp.service.InventoryService;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Keeps the stock records in line with the product catalog (topic product-events).
 *
 * <p>Kafka has no login, so anyone who can reach it could send a fake event. Every event is therefore checked with
 * product-service before it changes anything, and the product data comes from product-service, never from the
 * event:
 * <ul>
 * <li>CREATED creates the stock record if it is missing, with the product's name and starting stock;</li>
 * <li>UPDATED copies the product's current name;</li>
 * <li>DELETED removes the stock record, but only once product-service answers 404 for the product.</li>
 * </ul>
 * Handling the same event twice is harmless. A CREATED or UPDATED event for a product that product-service does
 * not know (404) is logged as a warning and skipped. Any other failure (product-service down, timeout, 5xx) is
 * not caught on purpose: the shared Kafka error handler then retries the event.
 */
@Component
@Slf4j
@RequiredArgsConstructor
public class ProductEventConsumer {

    private final InventoryService inventoryService;
    private final ProductClient productClient;

    @KafkaListener(topics = "${kafka.topic.product-events}")
    public void on(ProductEvent event) {
        boolean malformed = event == null || event.productId() == null || event.eventType() == null;
        if (malformed) {
            log.warn("Ignoring malformed product event: {}", event);
            return;
        }
        log.info("Received product event {} for product {}", event.eventType(), event.productId());
        switch (event.eventType()) {
            case CREATED -> createIfMissing(event);
            case UPDATED -> syncName(event);
            case DELETED -> deleteIfRemoved(event.productId());
            default -> log.info("Ignoring product event type {} for product {}", event.eventType(), event.productId());
        }
    }

    /**
     * CREATED: creates the stock record when product-service's direct call (POST /inventory/create-from-product)
     * did not do it. If the record exists (the usual case) nothing happens and product-service is not asked.
     * Otherwise the name and starting stock come from product-service. The event only supplies the reorder level
     * and the capacity; {@link InventoryService#createDefaultIfMissing} uses the defaults when they are not valid.
     */
    private void createIfMissing(ProductEvent event) {
        Long productId = event.productId();
        if (inventoryService.hasInventory(productId)) {
            log.debug("Inventory for product {} already exists; CREATED event needs no action", productId);
            return;
        }
        ProductSummary product = fetchProduct(event);
        if (product == null) {
            return;
        }
        int initialStock = product.quantity() == null ? 0 : product.quantity();
        try {
            boolean created = inventoryService.createDefaultIfMissing(productId, product.name(), initialStock,
                    event.reorderLevel(), event.maxCapacity());
            if (created) {
                log.info("Created default inventory record for product {} from CREATED event", productId);
            }
        } catch (DataIntegrityViolationException e) {
            // POST /inventory/create-from-product created the record at the same moment: nothing left to do
            log.info("Inventory for product {} was created concurrently; event ignored", productId);
        }
    }

    /** UPDATED: the stock record gets the name product-service has now; the name in the event is never used. */
    private void syncName(ProductEvent event) {
        ProductSummary product = fetchProduct(event);
        if (product != null) {
            inventoryService.syncProductName(event.productId(), product.name());
        }
    }

    /** The product as product-service has it; null (with a warning in the log) if product-service does not know it. */
    private ProductSummary fetchProduct(ProductEvent event) {
        ProductSummary product;
        try {
            product = productClient.getProductById(event.productId());
        } catch (FeignException.NotFound e) {
            product = null;
        }
        if (product == null) {
            log.warn("{} event for unknown product {} ignored", event.eventType(), event.productId());
        }
        return product;
    }

    /**
     * DELETED: removes the stock record, but only once product-service answers 404 for the product. If the
     * product still exists, the event is fake or out of date: it is logged as a warning and skipped.
     */
    private void deleteIfRemoved(Long productId) {
        if (productStillExists(productId)) {
            log.warn("DELETED event for product {} ignored: product-service still has the product", productId);
            return;
        }
        log.debug("product-service confirms that product {} is deleted", productId);
        boolean deleted = inventoryService.deleteForProduct(productId);
        if (!deleted) {
            log.info("No inventory record for deleted product {}; nothing to do", productId);
        }
    }

    /** False only when product-service answers 404. Any other failure is thrown, so the event is retried. */
    private boolean productStillExists(Long productId) {
        try {
            productClient.getProductById(productId);
            return true;
        } catch (FeignException.NotFound e) {
            return false;
        }
    }
}
