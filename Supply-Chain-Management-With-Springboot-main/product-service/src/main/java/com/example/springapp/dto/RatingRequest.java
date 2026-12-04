package com.example.springapp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;

/** Body of PUT /suppliers/{id}/rating. */
public record RatingRequest(@NotNull @DecimalMin("0.0") @DecimalMax("5.0") Double rating) {
}
