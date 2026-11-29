package com.example.springapp.models;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * One stock operation that carried an {@code operationId} (table "stock_operations", one row per id). The caller
 * of a reduce, release or restock chooses the id. Because of this row a repeated call is applied only once, and
 * the change can later be undone ("voided") by its id.
 *
 * <p>If the void arrives before the original call, a VOIDED row without kind and ledger type and with quantity 0
 * is stored (a "tombstone"). The original call is then refused with 409 when it arrives late.
 */
@Entity
@Table(name = "stock_operations", uniqueConstraints = @UniqueConstraint(name = "uk_stock_operations_operation_id",
        columnNames = "operation_id"))
@Getter
@Setter
@NoArgsConstructor
public class StockOperation {

    /** The stock call that carried the operationId. */
    public enum Kind {
        REDUCE, RELEASE, RESTOCK
    }

    public enum Status {
        APPLIED, VOIDED
    }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "operation_id", nullable = false, length = 100)
    private String operationId;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    /** null for a tombstone. */
    @Enumerated(EnumType.STRING)
    @Column(length = 20)
    private Kind kind;

    /** Units the operation moved (always positive for applied operations; 0 for a tombstone). */
    @Column(nullable = false)
    private int quantity;

    /** Type of the ledger entry ({@link StockTransaction}) the operation recorded; null for a tombstone. */
    @Enumerated(EnumType.STRING)
    @Column(name = "ledger_type", length = 20)
    private TransactionType ledgerType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Status status;

    @Column(name = "created_at", nullable = false)
    private LocalDateTime createdAt;

    @Column(name = "voided_at")
    private LocalDateTime voidedAt;

    public static StockOperation applied(String operationId, Long productId, Kind kind, int quantity,
            TransactionType ledgerType) {
        StockOperation operation = new StockOperation();
        operation.operationId = operationId;
        operation.productId = productId;
        operation.kind = kind;
        operation.quantity = quantity;
        operation.ledgerType = ledgerType;
        operation.status = Status.APPLIED;
        operation.createdAt = LocalDateTime.now();
        return operation;
    }

    /** Marks {@code operationId} as voided before it was ever applied. */
    public static StockOperation tombstone(String operationId, Long productId) {
        StockOperation operation = new StockOperation();
        operation.operationId = operationId;
        operation.productId = productId;
        operation.quantity = 0;
        operation.status = Status.VOIDED;
        operation.createdAt = LocalDateTime.now();
        operation.voidedAt = operation.createdAt;
        return operation;
    }

    public boolean isVoided() {
        return status == Status.VOIDED;
    }

    public void markVoided() {
        status = Status.VOIDED;
        voidedAt = LocalDateTime.now();
    }
}
