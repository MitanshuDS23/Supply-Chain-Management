package com.example.springapp.dto;

import java.util.List;

/** Body of inventory-service POST /inventory/sales-rates (at most 500 product ids per call). */
public record SalesRatesRequest(List<Long> productIds, int days) {
}
