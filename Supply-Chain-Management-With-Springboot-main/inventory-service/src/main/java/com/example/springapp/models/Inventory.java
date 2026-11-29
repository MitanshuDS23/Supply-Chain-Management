package com.example.springapp.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Stock record of one product. JSON: {@code {id, productId, productName, currentStock, reorderLevel,
 * maxCapacity, location, lastRestocked, averageDailyConsumption, lowStock}}.
 */
@Entity
@Table(name = "inventory")
@Getter
@Setter
@NoArgsConstructor
public class Inventory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "product_id", nullable = false, unique = true)
    private Long productId;

    @Column(name = "product_name")
    private String productName;

    @Column(name = "current_stock", nullable = false)
    private Integer currentStock;

    @Column(name = "reorder_level", nullable = false)
    private Integer reorderLevel;

    @Column(name = "max_capacity", nullable = false)
    private Integer maxCapacity;

    private String location;

    @Column(name = "last_restocked")
    private LocalDateTime lastRestocked;

    @Column(name = "average_daily_consumption")
    private Double averageDailyConsumption;

    /** Stock at or below the reorder level (the condition that raises LOW_STOCK_ALERT). */
    public boolean isLowStock() {
        return isLow(currentStock, reorderLevel);
    }

    public static boolean isLow(int stock, int reorderLevel) {
        return stock <= reorderLevel;
    }
}
