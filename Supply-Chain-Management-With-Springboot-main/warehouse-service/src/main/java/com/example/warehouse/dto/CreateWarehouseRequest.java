package com.example.warehouse.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CreateWarehouseRequest(
        @NotBlank(message = "code is required")
        @Pattern(regexp = WarehouseCodes.PATTERN, message = WarehouseCodes.MESSAGE) String code,
        @NotBlank(message = "name is required") @Size(max = 255) String name,
        @Size(max = 500) String address,
        @Size(max = 255) String city,
        @Size(max = 255) String country,
        @NotNull(message = "capacity is required") @Positive(message = "capacity must be greater than 0") Integer capacity,
        @Size(max = 100) String managerUsername) {
}
