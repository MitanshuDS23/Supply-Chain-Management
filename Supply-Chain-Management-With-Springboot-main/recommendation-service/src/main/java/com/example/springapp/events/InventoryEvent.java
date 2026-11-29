package com.example.springapp.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/**
 * inventory-events payload: {eventType, productId, productName, quantity (stock after the change),
 * threshold (reorder level), change, transactionType, timestamp}. Types are loose (String) so unknown
 * event types or timestamp formats never make a record undeliverable.
 */
@Getter
@Setter
@NoArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InventoryEvent {
    private String eventType;
    private Long productId;
    private String productName;
    private Integer quantity;
    private Integer threshold;
    private Integer change;
    private String transactionType;
    @Setter(AccessLevel.NONE)
    private String timestamp;

    /** Accepts ISO strings as well as legacy numeric/array encodings. */
    @JsonSetter("timestamp")
    public void setTimestamp(JsonNode node) {
        if (node == null || node.isNull()) {
            timestamp = null;
        } else {
            timestamp = node.isTextual() ? node.asText() : node.toString();
        }
    }
}
