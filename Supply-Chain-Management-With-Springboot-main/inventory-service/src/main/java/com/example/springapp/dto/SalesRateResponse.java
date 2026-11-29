package com.example.springapp.dto;

/** Net units sold (SALE minus RETURNED) over the last {@code days} days, and units per day. */
public record SalesRateResponse(Long productId, int days, long totalSold, double dailySalesRate) {
}
