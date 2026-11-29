package com.example.springapp.events;

import com.example.springapp.models.Inventory;
import com.example.springapp.models.TransactionType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** The consumed/produced event classes match the JSON shapes of docs/ARCHITECTURE.md section 4. */
class EventJsonTest {

    private final ObjectMapper mapper = new ObjectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @Test
    void readsTheContractOrderEvent() throws Exception {
        OrderEvent event = mapper.readValue("""
                { "eventType": "CONFIRMED", "orderId": 7, "customerId": "customer", "status": "CONFIRMED",
                  "totalAmount": 25.0, "shippingAddress": "1 Main St", "extra": true,
                  "items": [ { "productId": 1, "productName": "Milk", "quantity": 2, "unitPrice": 2.5 } ],
                  "timestamp": "2026-11-16T10:00:00Z" }""", OrderEvent.class);

        assertThat(event.orderId()).isEqualTo(7L);
        assertThat(event.itemCount()).isEqualTo(1);
        assertThat(event.items().get(0).quantity()).isEqualTo(2);
    }

    @Test
    void readsTheContractProductEventAndToleratesUnknownTypes() throws Exception {
        ProductEvent event = mapper.readValue("""
                { "eventType": "UPDATED", "productId": 1, "name": "Milk", "category": "Dairy", "price": 2.5,
                  "supplierId": "SUP-1001", "timestamp": "2026-11-16T10:00:00.123456" }""", ProductEvent.class);
        ProductEvent unknown = mapper.readValue("{\"eventType\":\"ARCHIVED\",\"productId\":1}", ProductEvent.class);

        assertThat(event.eventType()).isEqualTo(ProductEvent.EventType.UPDATED);
        assertThat(event.supplierId()).isEqualTo("SUP-1001");
        assertThat(unknown.eventType()).isEqualTo(ProductEvent.EventType.UNKNOWN);
    }

    @Test
    void writesTheContractInventoryEvent() throws Exception {
        Inventory inventory = new Inventory();
        inventory.setProductId(1L);
        inventory.setProductName("Milk");
        inventory.setCurrentStock(4);
        inventory.setReorderLevel(10);

        JsonNode json = mapper.valueToTree(InventoryEvent.of(InventoryEvent.EventType.LOW_STOCK_ALERT, inventory, -6,
                TransactionType.SALE));

        assertThat(json.get("eventType").asText()).isEqualTo("LOW_STOCK_ALERT");
        assertThat(json.get("productId").asLong()).isEqualTo(1);
        assertThat(json.get("productName").asText()).isEqualTo("Milk");
        assertThat(json.get("quantity").asInt()).isEqualTo(4);
        assertThat(json.get("threshold").asInt()).isEqualTo(10);
        assertThat(json.get("change").asInt()).isEqualTo(-6);
        assertThat(json.get("transactionType").asText()).isEqualTo("SALE");
        assertThat(json.get("timestamp").asText()).endsWith("Z");
    }
}
