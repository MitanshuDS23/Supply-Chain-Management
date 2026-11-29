package com.example.warehouse.repository;

import com.example.warehouse.domain.StockTransfer;
import com.example.warehouse.domain.TransferStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface StockTransferRepository extends JpaRepository<StockTransfer, Long> {

    List<StockTransfer> findAllByOrderByCreatedAtDescIdDesc();

    List<StockTransfer> findByStatusOrderByCreatedAtDescIdDesc(TransferStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from StockTransfer t where t.id = :id")
    Optional<StockTransfer> findByIdForUpdate(@Param("id") Long id);

    @Query("select case when count(t) > 0 then true else false end from StockTransfer t "
            + "where (t.sourceWarehouseId = :warehouseId or t.destinationWarehouseId = :warehouseId) "
            + "and t.status in :statuses")
    boolean existsForWarehouseInStatus(@Param("warehouseId") Long warehouseId,
            @Param("statuses") Collection<TransferStatus> statuses);
}
