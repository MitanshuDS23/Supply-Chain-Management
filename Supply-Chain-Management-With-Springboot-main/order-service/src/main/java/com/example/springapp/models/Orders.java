package com.example.springapp.models;

import com.example.common.web.ConflictException;
import jakarta.persistence.CascadeType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OrderBy;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.BatchSize;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * A customer order (table "orders"). The old column/field names (customerid, producerid, deliveryboyid) are
 * kept because the frontend uses them.
 */
@Entity
@Table(name = "orders", indexes = {
        @Index(name = "idx_orders_customer", columnList = "customerid"),
        @Index(name = "idx_orders_status", columnList = "status")
})
@Getter
@Setter
@NoArgsConstructor
public class Orders {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "customerid", nullable = false, length = 100)
    private String customerid;

    @Column(name = "producerid", length = 100)
    private String producerid;

    @Column(name = "deliveryboyid", length = 100)
    private String deliveryboyid;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private OrderStatus status;

    @Column(name = "order_date", nullable = false)
    private Instant orderDate;

    @Column(name = "total_amount", nullable = false, precision = 14, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "shipping_address", length = 500)
    private String shippingAddress;

    @Column(name = "notes", length = 500)
    private String notes;

    /** Loaded lazily, in batches, so listing N orders costs one extra query instead of N. */
    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("id ASC")
    @BatchSize(size = 100)
    private List<OrderItem> items = new ArrayList<>();

    /** Called by JPA just before the order is saved for the first time. */
    @PrePersist
    void onCreate() {
        if (orderDate == null) {
            orderDate = Instant.now();
        }
    }

    /** Adds a line and links it back to this order, so both are saved together. */
    public void addItem(OrderItem item) {
        item.setOrder(this);
        items.add(item);
    }

    /** Moves the order to {@code next} or fails with 409 when the lifecycle does not allow it. */
    public void transitionTo(OrderStatus next) {
        if (status == null || !status.canTransitionTo(next)) {
            throw new ConflictException("Order " + id + " cannot change from " + status + " to " + next);
        }
        status = next;
    }
}
