package com.example.springapp.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** The fields of inventory-service's Inventory JSON used for recommendations (others are ignored). */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class InventoryDTO {
    private Long id;
    private Long productId;
    private String productName;
    private Integer currentStock;
    private Integer reorderLevel;
    private Integer maxCapacity;
    private String location;
    private Double averageDailyConsumption;
}
