package com.example.springapp.repositories;

import com.example.springapp.models.Inventory;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/** Database access for the stock records (table "inventory"). */
public interface InventoryRepository extends JpaRepository<Inventory, Long> {

    Optional<Inventory> findByProductId(Long productId);

    boolean existsByProductId(Long productId);

    /**
     * SELECT ... FOR UPDATE: every stock change reads the row through this method. Two changes of the same
     * product therefore run one after the other, so the same units can never be sold twice.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Inventory i where i.productId = :productId")
    Optional<Inventory> findByProductIdForUpdate(@Param("productId") Long productId);

    @Query("select i from Inventory i where i.currentStock <= i.reorderLevel order by i.currentStock asc, i.productId asc")
    List<Inventory> findLowStockItems();
}
