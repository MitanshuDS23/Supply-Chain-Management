package com.example.shipment.dto;

import com.example.shipment.domain.ShipmentStatus;
import com.example.shipment.domain.TrackingEvent;

import java.time.LocalDateTime;

/** One entry of the tracking history inside the shipment JSON. */
public record TrackingEventResponse(Long id, ShipmentStatus status, String location, String description,
        String recordedBy, LocalDateTime timestamp) {

    public static TrackingEventResponse from(TrackingEvent event) {
        return new TrackingEventResponse(event.getId(), event.getStatus(), event.getLocation(),
                event.getDescription(), event.getRecordedBy(), event.getTimestamp());
    }
}
