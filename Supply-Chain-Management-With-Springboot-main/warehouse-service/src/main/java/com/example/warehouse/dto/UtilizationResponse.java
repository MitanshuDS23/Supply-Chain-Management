package com.example.warehouse.dto;

import java.math.BigDecimal;

public record UtilizationResponse(Long warehouseId, int capacity, long used, long available,
        BigDecimal utilizationPercent) {
}
