package com.example.springapp.service;

import com.example.springapp.models.UrgencyLevel;

/**
 * Pure restocking math. All inputs are null-safe (null counts as 0) and no rule divides by the reorder
 * level, so a reorder level of 0 is handled without special cases.
 */
public final class RecommendationCalculator {

    /** daysUntilStockout when no stockout can be forecast (no sales history) or it is 999+ days away. */
    public static final int NO_STOCKOUT_FORECAST = 999;
    static final int CRITICAL_DAYS = 3;
    static final int HIGH_DAYS = 7;

    private RecommendationCalculator() {
    }

    public static int orZero(Integer value) {
        return value == null ? 0 : value;
    }

    /** A recommendation is needed once stock is at or below the reorder level. */
    public static boolean needsRestock(int currentStock, int reorderLevel) {
        return currentStock <= reorderLevel;
    }

    /** currentStock <= percent% of reorderLevel (percent in 0..100). */
    public static boolean withinThreshold(int currentStock, int reorderLevel, double percent) {
        return currentStock * 100.0 <= reorderLevel * percent;
    }

    /** Units needed to refill to max capacity: max(0, maxCapacity - currentStock). */
    public static int recommendedQuantity(int maxCapacity, int currentStock) {
        return Math.max(0, maxCapacity - Math.max(0, currentStock));
    }

    /** The sales rate if positive, else the configured average daily consumption if positive, else 0. */
    public static double effectiveDailyRate(Double salesRate, Double averageDailyConsumption) {
        if (salesRate != null && salesRate > 0 && Double.isFinite(salesRate)) {
            return salesRate;
        }
        if (averageDailyConsumption != null && averageDailyConsumption > 0 && Double.isFinite(averageDailyConsumption)) {
            return averageDailyConsumption;
        }
        return 0.0;
    }

    /**
     * ceil(stock / rate); 0 when already out of stock; {@link #NO_STOCKOUT_FORECAST} when the rate is 0
     * (no forecast possible) or the result would be 999 days or more.
     */
    public static int daysUntilStockout(int currentStock, double dailyRate) {
        if (currentStock <= 0) {
            return 0;
        }
        if (!(dailyRate > 0) || !Double.isFinite(dailyRate)) {
            return NO_STOCKOUT_FORECAST;
        }
        double days = Math.ceil(currentStock / dailyRate);
        return days >= NO_STOCKOUT_FORECAST ? NO_STOCKOUT_FORECAST : (int) days;
    }

    /**
     * CRITICAL: out of stock, stockout within 3 days, or stock <= 10% of the reorder level.
     * HIGH: stock <= 50% of the reorder level or stockout within 7 days. Otherwise MEDIUM.
     */
    public static UrgencyLevel urgency(int currentStock, int reorderLevel, int daysUntilStockout) {
        long stock = Math.max(0, currentStock);
        long reorder = Math.max(0, reorderLevel);
        if (stock == 0 || daysUntilStockout <= CRITICAL_DAYS || stock * 10 <= reorder) {
            return UrgencyLevel.CRITICAL;
        }
        if (stock * 2 <= reorder || daysUntilStockout <= HIGH_DAYS) {
            return UrgencyLevel.HIGH;
        }
        return UrgencyLevel.MEDIUM;
    }
}
