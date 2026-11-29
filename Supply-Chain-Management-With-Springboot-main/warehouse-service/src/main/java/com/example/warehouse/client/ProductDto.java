package com.example.warehouse.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Subset of product-service's Product JSON that the warehouse needs. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductDto(Long id, String name) {
}
