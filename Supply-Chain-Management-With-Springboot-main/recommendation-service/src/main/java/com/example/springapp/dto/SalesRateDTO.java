package com.example.springapp.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Element of POST /inventory/sales-rates: {productId, days, totalSold, dailySalesRate}. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record SalesRateDTO(Long productId, Integer days, Long totalSold, Double dailySalesRate) {
}
