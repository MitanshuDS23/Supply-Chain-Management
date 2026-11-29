package com.example.springapp.models;

import com.example.common.web.BadRequestException;

import java.util.Arrays;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The status of an order. Allowed moves: {@code PLACED -> CONFIRMED -> SHIPPED -> DELIVERED}, and
 * {@code PLACED | CONFIRMED -> CANCELLED}. Every other move is rejected.
 */
public enum OrderStatus {
    PLACED, CONFIRMED, SHIPPED, DELIVERED, CANCELLED;

    /** For every status: the statuses an order may move to from there. */
    private static final Map<OrderStatus, Set<OrderStatus>> TRANSITIONS = new EnumMap<>(OrderStatus.class);

    static {
        TRANSITIONS.put(PLACED, EnumSet.of(CONFIRMED, CANCELLED));
        TRANSITIONS.put(CONFIRMED, EnumSet.of(SHIPPED, CANCELLED));
        TRANSITIONS.put(SHIPPED, EnumSet.of(DELIVERED));
        TRANSITIONS.put(DELIVERED, EnumSet.noneOf(OrderStatus.class));
        TRANSITIONS.put(CANCELLED, EnumSet.noneOf(OrderStatus.class));
    }

    public boolean canTransitionTo(OrderStatus next) {
        return next != null && TRANSITIONS.get(this).contains(next);
    }

    /** Stock is still reserved for the order and nothing has left the warehouse yet. */
    public boolean holdsReservedStock() {
        return this == PLACED || this == CONFIRMED;
    }

    /** Reads a status from text, ignoring upper/lower case and spaces around it. An unknown value is a 400. */
    public static OrderStatus parse(String raw) {
        if (raw != null) {
            String normalized = raw.trim().toUpperCase(Locale.ROOT);
            for (OrderStatus status : values()) {
                if (status.name().equals(normalized)) {
                    return status;
                }
            }
        }
        String allowedValues = Arrays.stream(values()).map(Enum::name).collect(Collectors.joining(", "));
        throw new BadRequestException("Unknown order status '" + raw + "'. Allowed values: " + allowedValues);
    }
}
