package com.example.notification.events;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/**
 * Idempotency key of a consumed event: SHA-256 of topic + the event's full content. Events without a
 * timestamp cannot be told apart by content, so their Kafka position is added (redeliveries of the same
 * record still collapse).
 */
public final class EventKeys {

    private EventKeys() {
    }

    public static String of(String topic, PlatformEvent event, int partition, long offset) {
        String identity = topic + "|" + event + (event.hasTimestamp() ? "" : "|" + partition + ":" + offset);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }
}
