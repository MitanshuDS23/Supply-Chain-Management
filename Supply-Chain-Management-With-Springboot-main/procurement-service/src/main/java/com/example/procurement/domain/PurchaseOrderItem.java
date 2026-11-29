package com.example.procurement.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * One line of a purchase order (table "purchase_order_items"): a product, how many units were ordered and
 * received so far, and what one unit costs.
 */
@Entity
@Table(name = "purchase_order_items",
        uniqueConstraints = @UniqueConstraint(name = "uk_po_item_product", columnNames = {"purchase_order_id", "product_id"}),
        indexes = @Index(name = "idx_po_item_product", columnList = "product_id"))
@Getter
@Setter
@NoArgsConstructor
public class PurchaseOrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "purchase_order_id", nullable = false)
    private PurchaseOrder purchaseOrder;

    @Column(name = "product_id", nullable = false)
    private Long productId;

    @Column(name = "product_name")
    private String productName;

    @Column(nullable = false)
    private int quantity;

    @Column(name = "received_quantity", nullable = false)
    private int receivedQuantity;

    @Column(name = "unit_cost", nullable = false, precision = 13, scale = 2)
    private BigDecimal unitCost;

    @Column(name = "line_total", nullable = false, precision = 15, scale = 2)
    private BigDecimal lineTotal;

    public PurchaseOrderItem(Long productId, String productName, int quantity, BigDecimal unitCost) {
        this.productId = productId;
        this.productName = productName;
        this.quantity = quantity;
        this.unitCost = unitCost;
        recalculateLineTotal();
    }

    /** Rounds the unit cost to 2 decimals, sets the line total (unit cost x quantity) and returns it. */
    public BigDecimal recalculateLineTotal() {
        unitCost = unitCost.setScale(PurchaseOrder.MONEY_SCALE, RoundingMode.HALF_UP);
        lineTotal = unitCost.multiply(BigDecimal.valueOf(quantity)).setScale(PurchaseOrder.MONEY_SCALE, RoundingMode.HALF_UP);
        return lineTotal;
    }

    /** How many units are still to be received. */
    public int getRemainingQuantity() {
        return quantity - receivedQuantity;
    }

    /** True when everything that was ordered on this line has been received. */
    public boolean isFullyReceived() {
        return receivedQuantity >= quantity;
    }
}
