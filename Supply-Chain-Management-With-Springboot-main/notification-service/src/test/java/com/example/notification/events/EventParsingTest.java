package com.example.notification.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class EventParsingTest {

    private final ObjectMapper json = JsonMapper.builder().findAndAddModules().build();

    @Test
    void contractEventParsesWithNumericIdsAndUnknownFields() throws Exception {
        OrderEvent e = json.readValue("""
                {"eventType":"CONFIRMED","orderId":7,"customerId":"customer","status":"CONFIRMED",
                 "totalAmount":25.0,"shippingAddress":"1 Main St",
                 "items":[{"productId":1,"productName":"Milk","quantity":2,"unitPrice":2.5}],
                 "timestamp":"2026-11-16T10:00:00Z","somethingNew":true}""", OrderEvent.class);
        assertThat(e.orderId()).isEqualTo("7");
        assertThat(e.type()).isEqualTo("CONFIRMED");
        assertThat(e.hasTimestamp()).isTrue();
    }

    @Test
    void timestampInAnyShapeAndLegacyFieldNamesAreAccepted() throws Exception {
        OrderEvent e = json.readValue("""
                {"eventType":"confirmed","orderId":"7","customerid":"customer","timestamp":[2026,11,16,10,0,0]}""",
                OrderEvent.class);
        assertThat(e.customerId()).isEqualTo("customer");
        assertThat(e.type()).isEqualTo("CONFIRMED");
        assertThat(e.hasTimestamp()).isTrue();

        InventoryEvent i = json.readValue("{\"eventType\":\"LOW_STOCK_ALERT\",\"productId\":1,\"quantity\":4}",
                InventoryEvent.class);
        assertThat(i.quantity()).isEqualTo("4");
        assertThat(i.hasTimestamp()).isFalse();
    }

    @Test
    void eventKeyIsStablePerContentAndUsesOffsetOnlyWithoutTimestamp() throws Exception {
        String body = "{\"eventType\":\"LOW_STOCK_ALERT\",\"productId\":1,\"quantity\":4,\"timestamp\":\"t1\"}";
        InventoryEvent a = json.readValue(body, InventoryEvent.class);
        InventoryEvent b = json.readValue(body, InventoryEvent.class);
        assertThat(EventKeys.of("inventory-events", a, 0, 1)).isEqualTo(EventKeys.of("inventory-events", b, 2, 99))
                .hasSize(64);
        InventoryEvent later = json.readValue(body.replace("t1", "t2"), InventoryEvent.class);
        assertThat(EventKeys.of("inventory-events", later, 0, 1)).isNotEqualTo(EventKeys.of("inventory-events", a, 0, 1));
        assertThat(EventKeys.of("other-topic", a, 0, 1)).isNotEqualTo(EventKeys.of("inventory-events", a, 0, 1));

        InventoryEvent noTs = json.readValue("{\"eventType\":\"LOW_STOCK_ALERT\",\"productId\":1}", InventoryEvent.class);
        assertThat(EventKeys.of("inventory-events", noTs, 0, 1)).isEqualTo(EventKeys.of("inventory-events", noTs, 0, 1))
                .isNotEqualTo(EventKeys.of("inventory-events", noTs, 0, 2));
    }
}
