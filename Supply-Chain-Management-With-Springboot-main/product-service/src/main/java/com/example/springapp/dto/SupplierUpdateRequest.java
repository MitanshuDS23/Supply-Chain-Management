package com.example.springapp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Body of PUT /suppliers/{id}. Only the fields that are sent are changed (the id cannot change). */
public record SupplierUpdateRequest(
        // same rule as the name in ProductUpdateRequest
        @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") @Size(max = 255) String name,
        @Size(max = 255) String contactPerson,
        @Email @Size(max = 255) String email,
        @Size(max = 50) String phone,
        @Size(max = 500) String address,
        @DecimalMin("0.0") @DecimalMax("5.0") Double rating) {
}
