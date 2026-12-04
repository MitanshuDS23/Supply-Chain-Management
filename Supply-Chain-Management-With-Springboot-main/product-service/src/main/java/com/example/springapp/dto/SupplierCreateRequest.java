package com.example.springapp.dto;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Body of POST /suppliers. A missing or blank id gets the next free one (SUP-1001, SUP-1002, ...). */
public record SupplierCreateRequest(
        @Size(max = 50) String id,
        @NotBlank @Size(max = 255) String name,
        @Size(max = 255) String contactPerson,
        @Email @Size(max = 255) String email,
        @Size(max = 50) String phone,
        @Size(max = 500) String address,
        @DecimalMin("0.0") @DecimalMax("5.0") Double rating) {
}
