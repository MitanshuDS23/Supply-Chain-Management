package com.example.springapp.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/** POST /inventory/sales-rates: up to {@link #MAX_PRODUCT_IDS} product ids; {@code days} defaults to 30. */
public record SalesRatesRequest(
        @NotNull @Size(max = MAX_PRODUCT_IDS) List<@NotNull @Positive Long> productIds,
        @Min(1) @Max(3650) Integer days) {

    public static final int MAX_PRODUCT_IDS = 500;
    public static final int DEFAULT_DAYS = 30;

    public int daysOrDefault() {
        return days == null ? DEFAULT_DAYS : days;
    }
}
