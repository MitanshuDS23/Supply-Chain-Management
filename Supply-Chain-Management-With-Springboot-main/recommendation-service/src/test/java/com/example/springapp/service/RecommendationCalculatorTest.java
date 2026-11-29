package com.example.springapp.service;

import com.example.springapp.models.UrgencyLevel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static com.example.springapp.service.RecommendationCalculator.NO_STOCKOUT_FORECAST;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

class RecommendationCalculatorTest {

    @ParameterizedTest(name = "stock={0} reorder={1} days={2} -> {3}")
    @CsvSource({
            // out of stock is always critical
            "0, 10, 999, CRITICAL",
            "0, 0, 999, CRITICAL",
            // <= 10% of reorder level
            "1, 10, 999, CRITICAL",
            "10, 100, 999, CRITICAL",
            "11, 100, 999, HIGH",
            // <= 50% of reorder level
            "5, 10, 999, HIGH",
            "50, 100, 999, HIGH",
            "51, 100, 999, MEDIUM",
            "10, 10, 999, MEDIUM",
            // stockout forecast
            "60, 100, 3, CRITICAL",
            "60, 100, 4, HIGH",
            "60, 100, 7, HIGH",
            "60, 100, 8, MEDIUM",
            // negative stock is treated as empty
            "-3, 10, 999, CRITICAL"
    })
    void urgency(int stock, int reorderLevel, int days, UrgencyLevel expected) {
        assertThat(RecommendationCalculator.urgency(stock, reorderLevel, days)).isEqualTo(expected);
    }

    @Test
    void reorderLevelZeroNeverDividesByZero() {
        assertThatCode(() -> {
            RecommendationCalculator.urgency(0, 0, NO_STOCKOUT_FORECAST);
            RecommendationCalculator.urgency(5, 0, NO_STOCKOUT_FORECAST);
            RecommendationCalculator.withinThreshold(0, 0, 50);
        }).doesNotThrowAnyException();
        assertThat(RecommendationCalculator.needsRestock(0, 0)).isTrue();
        assertThat(RecommendationCalculator.needsRestock(5, 0)).isFalse();
        assertThat(RecommendationCalculator.urgency(5, 0, NO_STOCKOUT_FORECAST)).isEqualTo(UrgencyLevel.MEDIUM);
    }

    @ParameterizedTest(name = "max={0} stock={1} -> {2}")
    @CsvSource({ "100, 20, 80", "100, 0, 100", "0, 0, 0", "50, 80, 0", "100, -5, 100" })
    void recommendedQuantityRefillsToMaxCapacity(int maxCapacity, int stock, int expected) {
        assertThat(RecommendationCalculator.recommendedQuantity(maxCapacity, stock)).isEqualTo(expected);
    }

    @Test
    void daysUntilStockout() {
        assertThat(RecommendationCalculator.daysUntilStockout(10, 3.0)).isEqualTo(4);
        assertThat(RecommendationCalculator.daysUntilStockout(9, 3.0)).isEqualTo(3);
        assertThat(RecommendationCalculator.daysUntilStockout(10, 0.0)).isEqualTo(NO_STOCKOUT_FORECAST);
        assertThat(RecommendationCalculator.daysUntilStockout(10, Double.NaN)).isEqualTo(NO_STOCKOUT_FORECAST);
        assertThat(RecommendationCalculator.daysUntilStockout(0, 0.0)).isZero();
        assertThat(RecommendationCalculator.daysUntilStockout(1_000_000, 0.5)).isEqualTo(NO_STOCKOUT_FORECAST);
    }

    @Test
    void effectiveRatePrefersSalesRateThenConsumption() {
        assertThat(RecommendationCalculator.effectiveDailyRate(2.0, 5.0)).isEqualTo(2.0);
        assertThat(RecommendationCalculator.effectiveDailyRate(0.0, 1.5)).isEqualTo(1.5);
        assertThat(RecommendationCalculator.effectiveDailyRate(null, 1.5)).isEqualTo(1.5);
        assertThat(RecommendationCalculator.effectiveDailyRate(null, null)).isZero();
        assertThat(RecommendationCalculator.effectiveDailyRate(-1.0, 0.0)).isZero();
    }

    @Test
    void thresholdIsPercentOfReorderLevel() {
        assertThat(RecommendationCalculator.withinThreshold(2, 10, 20)).isTrue();
        assertThat(RecommendationCalculator.withinThreshold(3, 10, 20)).isFalse();
        assertThat(RecommendationCalculator.withinThreshold(10, 10, 100)).isTrue();
        assertThat(RecommendationCalculator.withinThreshold(1, 10, 0)).isFalse();
    }

    @Test
    void nullsCountAsZero() {
        assertThat(RecommendationCalculator.orZero(null)).isZero();
        assertThat(RecommendationCalculator.orZero(7)).isEqualTo(7);
    }
}
