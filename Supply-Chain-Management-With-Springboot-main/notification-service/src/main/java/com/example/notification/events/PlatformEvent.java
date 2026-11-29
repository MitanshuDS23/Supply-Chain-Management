package com.example.notification.events;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.Locale;

/** Common shape of every consumed event. */
public interface PlatformEvent {

    String eventType();

    JsonNode timestamp();

    default String type() {
        return eventType() == null ? "" : eventType().trim().toUpperCase(Locale.ROOT);
    }

    default boolean hasTimestamp() {
        return timestamp() != null && !timestamp().isNull() && !timestamp().isMissingNode();
    }
}
