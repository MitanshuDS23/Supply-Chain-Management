package com.example.procurement.repository;

import com.example.procurement.domain.PurchaseOrder;
import com.example.procurement.domain.PurchaseOrderStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Database access for purchase orders. */
public interface PurchaseOrderRepository extends JpaRepository<PurchaseOrder, Long>,
        JpaSpecificationExecutor<PurchaseOrder> {

    /** Loads the PO together with its items in one query (used to show one PO). */
    @EntityGraph(attributePaths = "items")
    @Query("select po from PurchaseOrder po where po.id = :id")
    Optional<PurchaseOrder> findWithItemsById(@Param("id") Long id);

    /**
     * Loads the PO and locks its row until the transaction ends, so two changes of the same PO (for example
     * two receipts) run one after the other, never together.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select po from PurchaseOrder po where po.id = :id")
    Optional<PurchaseOrder> findByIdForUpdate(@Param("id") Long id);

    /** True when a PO whose status is not in {@code closed} contains the product. */
    @Query("select case when count(po) > 0 then true else false end from PurchaseOrder po join po.items i "
            + "where i.productId = :productId and po.status not in :closed")
    boolean existsOpenOrderForProduct(@Param("productId") Long productId,
            @Param("closed") Collection<PurchaseOrderStatus> closed);

    /** How many POs whose status is not in {@code closed} contain the product. */
    @Query("select count(distinct po.id) from PurchaseOrder po join po.items i "
            + "where i.productId = :productId and po.status not in :closed")
    long countOpenOrdersForProduct(@Param("productId") Long productId,
            @Param("closed") Collection<PurchaseOrderStatus> closed);

    /** One row {status, number of POs} per status; only the supplier's POs when {@code supplierId} is given. */
    @Query("select po.status, count(po) from PurchaseOrder po "
            + "where (:supplierId is null or po.supplierId = :supplierId) group by po.status")
    List<Object[]> countByStatus(@Param("supplierId") String supplierId);

    /** Value still to be received: sum of (quantity - receivedQuantity) * unitCost over the lines of the POs. */
    @Query("select coalesce(sum((i.quantity - i.receivedQuantity) * i.unitCost), 0) from PurchaseOrder po "
            + "join po.items i "
            + "where po.status in :statuses and (:supplierId is null or po.supplierId = :supplierId)")
    BigDecimal sumOpenValue(@Param("statuses") Collection<PurchaseOrderStatus> statuses,
            @Param("supplierId") String supplierId);

    /** List filter "status = ?". A null status means: do not filter on the status. */
    static Specification<PurchaseOrder> hasStatus(PurchaseOrderStatus status) {
        return (root, query, cb) -> status == null ? null : cb.equal(root.get("status"), status);
    }

    /** List filter "supplierId = ?". A null supplierId means: do not filter on the supplier. */
    static Specification<PurchaseOrder> hasSupplier(String supplierId) {
        return (root, query, cb) -> supplierId == null ? null : cb.equal(root.get("supplierId"), supplierId);
    }
}
