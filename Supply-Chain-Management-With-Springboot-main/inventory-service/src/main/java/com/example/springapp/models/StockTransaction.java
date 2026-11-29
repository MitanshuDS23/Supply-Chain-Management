package com.example.springapp.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * One entry of the stock ledger (table "stock_transactions"), written for every stock change. {@code quantity}
 * is the change with its sign ({@code newStock - previousStock}): negative for SALE/DAMAGED, positive for
 * RESTOCK/RETURNED.
 */
@Entity
@Table(name = "stock_transactions", indexes = @Index(name = "idx_stock_tx_product_date",
        columnList = "product_id, transaction_date"))
@Getter
@Setter
@NoArgsConstructor
public class StockTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Enumerated(EnumType.STRING)
    @Column(name = "transaction_type", nullable = false, length = 20)
    private TransactionType transactionType;

    @Column(nullable = false)
    private Integer quantity;

    @Column(name = "previous_stock", nullable = false)
    private Integer previousStock;

    @Column(name = "new_stock", nullable = false)
    private Integer newStock;

    @Column(name = "transaction_date", nullable = false)
    private LocalDateTime transactionDate;

    @Column(name = "performed_by")
    private String performedBy;

    @Column(length = 500)
    private String notes;

    public static StockTransaction of(Long productId, TransactionType type, int previousStock, int newStock,
            String performedBy, String notes) {
        StockTransaction transaction = new StockTransaction();
        transaction.productId = productId;
        transaction.transactionType = type;
        transaction.previousStock = previousStock;
        transaction.newStock = newStock;
        transaction.quantity = newStock - previousStock;
        transaction.performedBy = performedBy;
        transaction.notes = notes;
        transaction.transactionDate = LocalDateTime.now();
        return transaction;
    }

    @PrePersist
    void onCreate() {
        if (transactionDate == null) {
            transactionDate = LocalDateTime.now();
        }
    }
}
