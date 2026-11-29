package com.example.procurement.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** The part of product-service's Supplier JSON that procurement needs. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SupplierDto(String id, String name) {
}
