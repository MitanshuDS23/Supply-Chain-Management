package com.example.springapp.dto;

import com.example.springapp.models.Supplier;

/** {@code {message, supplier}} body of supplier write operations. */
public record SupplierResponse(String message, Supplier supplier) {
}
