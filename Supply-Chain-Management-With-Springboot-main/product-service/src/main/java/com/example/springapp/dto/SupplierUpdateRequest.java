package com.example.springapp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** PUT /suppliers/{id}: partial update, {@code null} fields are left untouched (the id cannot change). */
public record SupplierUpdateRequest(
        @Pattern(regexp = "(?s).*\\S.*", message = "must not be blank") @Size(max = 255) String name,
        @Size(max = 255) String contactPerson,
        @Email @Size(max = 255) String email,
        @Size(max = 50) String phone,
        @Size(max = 500) String address,
        @DecimalMin("0.0") @DecimalMax("5.0") Double rating) {
}
