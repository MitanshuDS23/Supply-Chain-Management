package com.example.springapp.dto;

import com.example.springapp.models.Supplier;

/** Answer of the supplier create and update endpoints. */
public record SupplierResponse(String message, Supplier supplier) {
}
