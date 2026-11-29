package com.example.warehouse.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** Quantity of one product held in one warehouse. */
@Entity
@Table(name = "warehouse_stock",
        uniqueConstraints = @UniqueConstraint(name = "uk_stock_warehouse_product", columnNames = {"warehouse_id", "product_id"}),
        indexes = @Index(name = "idx_stock_product", columnList = "product_id"))
@Getter
@Setter
@NoArgsConstructor
public class WarehouseStock {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "warehouse_id", nullable = false)
    private Long warehouseId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "product_name")
    private String productName;

    @Column(name = "bin_location", length = 64)
    private String binLocation;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public WarehouseStock(Long warehouseId, Long productId, String productName) {
        this.warehouseId = warehouseId;
        this.productId = productId;
        this.productName = productName;
    }

    @PrePersist
    @PreUpdate
    void touch() {
        updatedAt = Instant.now();
    }
}
