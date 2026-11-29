package com.example.procurement.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/** The part of product-service's Product JSON that procurement needs. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProductDto(Long id, String name, BigDecimal price, String supplierId, String supplierName) {
}
