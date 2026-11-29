package com.example.springapp.consumers;

import com.example.springapp.dto.TopProduct;
import com.example.springapp.events.InventoryEvent;
import com.example.springapp.events.OrderEvent;
import com.example.springapp.service.InventoryAlertBuffer;
import com.example.springapp.service.TopProductsTracker;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ConsumersTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void orderEventsFeedPopularity() throws Exception {
        TopProductsTracker tracker = new TopProductsTracker();
        OrderEventConsumer consumer = new OrderEventConsumer(tracker);

        consumer.on(mapper.readValue("""
                {"eventType":"CREATED","orderId":7,"customerId":"customer","status":"PLACED","totalAmount":25.0,
                 "items":[{"productId":1,"productName":"Milk","quantity":2,"unitPrice":2.5}],
                 "timestamp":"2026-11-16T10:00:00Z"}""", OrderEvent.class));
        consumer.on(mapper.readValue("""
                {"eventType":"CREATED","orderId":8,"items":[{"productId":1,"productName":"Milk","quantity":3}]}""",
                OrderEvent.class));
        consumer.on(mapper.readValue("{\"eventType\":\"CONFIRMED\",\"orderId\":8}", OrderEvent.class));
        consumer.on(mapper.readValue("{\"eventType\":\"CANCELLED\",\"orderId\":7}", OrderEvent.class));

        assertThat(tracker.top(10)).containsExactly(new TopProduct(1L, "Milk", 3));
    }

    @Test
    void onlyLowStockAndOutOfStockEventsAreBuffered() throws Exception {
        InventoryAlertBuffer buffer = new InventoryAlertBuffer();
        InventoryEventConsumer consumer = new InventoryEventConsumer(buffer);

        consumer.on(mapper.readValue("""
                {"eventType":"STOCK_UPDATED","productId":1,"quantity":40,"threshold":10}""", InventoryEvent.class));
        consumer.on(mapper.readValue("""
                {"eventType":"LOW_STOCK_ALERT","productId":1,"productName":"Milk","quantity":4,"threshold":10,
                 "change":-6,"transactionType":"SALE","timestamp":"2026-11-16T10:00:00Z"}""", InventoryEvent.class));
        consumer.on(mapper.readValue("""
                {"eventType":"OUT_OF_STOCK","productId":2,"quantity":0,"threshold":5,
                 "timestamp":[2026,11,16,10,0,0]}""", InventoryEvent.class));

        List<InventoryAlertBuffer.InventoryAlert> recent = buffer.recent();
        assertThat(recent).extracting(InventoryAlertBuffer.InventoryAlert::eventType)
                .containsExactly("OUT_OF_STOCK", "LOW_STOCK_ALERT");
        assertThat(recent.get(0).timestamp()).isEqualTo("[2026,11,16,10,0,0]");
        assertThat(recent.get(1).timestamp()).isEqualTo("2026-11-16T10:00:00Z");
        assertThat(recent.get(1).receivedAt()).isNotNull();
    }
}
