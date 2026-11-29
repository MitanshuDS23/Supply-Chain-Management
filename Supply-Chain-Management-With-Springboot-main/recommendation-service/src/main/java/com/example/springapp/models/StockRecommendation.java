package com.example.springapp.models;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Restocking recommendation (contract JSON). {@code daysUntilStockout} is
 * {@link com.example.springapp.service.RecommendationCalculator#NO_STOCKOUT_FORECAST} (999) when there is no
 * sales history to forecast from (or the forecast is 999 days or more); {@code dailySalesRate} is the rate
 * actually used: the 30-day sales rate from inventory-service, else the configured average daily consumption.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class StockRecommendation {
    private Long productId;
    private String productName;
    private Integer currentStock;
    private Integer reorderLevel;
    private Integer maxCapacity;
    private Integer recommendedQuantity;
    private UrgencyLevel urgencyLevel;
    private String supplierId;
    private String supplierName;
    private Integer daysUntilStockout;
    private Double dailySalesRate;
}
