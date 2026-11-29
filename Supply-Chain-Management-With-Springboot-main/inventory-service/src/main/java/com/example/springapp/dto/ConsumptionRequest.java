package com.example.springapp.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/** PUT /inventory/consumption/{productId}: the average number of units used per day. */
public record ConsumptionRequest(@NotNull @PositiveOrZero Double averageDailyConsumption) {
}
