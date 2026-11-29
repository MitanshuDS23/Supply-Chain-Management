package com.example.springapp.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * A product of the catalog (table "products").
 *
 * <p>{@code @Version} protects against lost updates: when two people save the same product at the same time,
 * the second save fails with 409 instead of overwriting the first. {@code @DynamicUpdate} makes each UPDATE
 * write only the columns that changed. The class is not Serializable on purpose: in Redis it is stored as JSON.
 */
@Entity
@Table(name = "products", indexes = {
        @Index(name = "idx_products_category", columnList = "category"),
        @Index(name = "idx_products_supplier", columnList = "supplier_id")
})
@DynamicUpdate
@Getter
@Setter
@NoArgsConstructor
public class Product {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String name;

    @Column(length = 100)
    private String category;

    @Column(length = 500)
    private String description;

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    /** Optional; unique when set (MySQL allows several NULLs in a unique index). */
    @Column(unique = true, length = 64)
    private String barcode;

    @Column(name = "supplier_id", length = 50)
    private String supplierId;

    /** Denormalized from the supplier; kept in sync when the supplier is renamed. */
    @Column(name = "supplier_name")
    private String supplierName;

    /** Starting stock given when the product was created. The live stock is kept by inventory-service. */
    private Integer quantity;

    /** Version number for the lost-update check; Hibernate increases it on every update. */
    @Version
    @Column(nullable = false, columnDefinition = "bigint not null default 0")
    @Setter(AccessLevel.NONE)
    private long version;

    @Column(name = "created_date", updatable = false)
    private LocalDateTime createdDate;

    @Column(name = "updated_date")
    private LocalDateTime updatedDate;

    @PrePersist
    void onCreate() {
        createdDate = LocalDateTime.now();
        updatedDate = createdDate;
    }

    @PreUpdate
    void onUpdate() {
        updatedDate = LocalDateTime.now();
    }
}
