package com.example.warehouse.repository;

import com.example.warehouse.domain.WarehouseStock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface WarehouseStockRepository extends JpaRepository<WarehouseStock, Long> {

    List<WarehouseStock> findByWarehouseIdOrderByProductIdAsc(Long warehouseId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from WarehouseStock s where s.warehouseId = :warehouseId and s.productId = :productId")
    Optional<WarehouseStock> findForUpdate(@Param("warehouseId") Long warehouseId, @Param("productId") Long productId);

    /** Projection (does not load the entity into the persistence context before it is locked). */
    @Query("select s.productName from WarehouseStock s where s.warehouseId = :warehouseId and s.productId = :productId")
    Optional<String> findProductName(@Param("warehouseId") Long warehouseId, @Param("productId") Long productId);

    @Query("select coalesce(sum(s.quantity), 0) from WarehouseStock s where s.warehouseId = :warehouseId")
    long sumQuantity(@Param("warehouseId") Long warehouseId);
}
