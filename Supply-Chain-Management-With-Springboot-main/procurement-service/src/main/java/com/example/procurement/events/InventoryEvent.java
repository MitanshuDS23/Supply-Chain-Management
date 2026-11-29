package com.example.procurement.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Payload of topic {@code inventory-events} (see docs/ARCHITECTURE.md section 4). {@code quantity} is the
 * stock after the change, {@code threshold} is the reorder level. {@code eventType} is a plain String, so an
 * event type this service does not know is ignored instead of failing when the event is read. The timestamp
 * is not needed here, so it is not mapped.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InventoryEvent {

    public static final String LOW_STOCK_ALERT = "LOW_STOCK_ALERT";
    public static final String OUT_OF_STOCK = "OUT_OF_STOCK";

    private String eventType;
    private Long productId;
    private String productName;
    private Integer quantity;
    private Integer threshold;
    private Integer change;
    private String transactionType;

    /** True for the two event types that start an automatic re-order. */
    public boolean isReorderTrigger() {
        return LOW_STOCK_ALERT.equals(eventType) || OUT_OF_STOCK.equals(eventType);
    }
}
