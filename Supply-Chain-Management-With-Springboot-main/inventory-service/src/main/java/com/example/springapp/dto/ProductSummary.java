package com.example.springapp.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The part of product-service's Product JSON that inventory needs. {@code quantity} is the initial stock the product
 * was created with (product-service never changes it afterwards); null means 0.
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductSummary(Long id, String name, Integer quantity) {
}
