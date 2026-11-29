package com.example.warehouse.dto;

import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** Partial update: null fields stay untouched. {@code active=false} follows the same rules as DELETE. */
public record UpdateWarehouseRequest(
        @Pattern(regexp = WarehouseCodes.PATTERN, message = WarehouseCodes.MESSAGE) String code,
        @Size(max = 255) @Pattern(regexp = ".*\\S.*", message = "name must not be blank") String name,
        @Size(max = 500) String address,
        @Size(max = 255) String city,
        @Size(max = 255) String country,
        @Positive(message = "capacity must be greater than 0") Integer capacity,
        @Size(max = 100) String managerUsername,
        Boolean active) {
}
