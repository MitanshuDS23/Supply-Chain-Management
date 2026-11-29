package com.example.billing.repository;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.InvoiceType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

/** Database access for invoices. The "ForUpdate" methods lock the rows they read until the transaction ends. */
public interface InvoiceRepository extends JpaRepository<Invoice, Long> {

    /** Loads one invoice and locks its row, so a payment, a cancel and the overdue check wait for each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Invoice i where i.id = :id")
    Optional<Invoice> findByIdForUpdate(@Param("id") Long id);

    boolean existsBySourceKey(String sourceKey);

    boolean existsByTypeAndOrderId(InvoiceType type, Long orderId);

    boolean existsByTypeAndPurchaseOrderId(InvoiceType type, Long purchaseOrderId);

    boolean existsByTypeAndOrderIdAndStatusNot(InvoiceType type, Long orderId, InvoiceStatus status);

    boolean existsByTypeAndPurchaseOrderIdAndStatusNot(InvoiceType type, Long purchaseOrderId, InvoiceStatus status);

    List<Invoice> findByOrderIdOrderByCreatedAtDescIdDesc(Long orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Invoice i where i.type = :type and i.orderId = :orderId and i.status <> :excluded")
    List<Invoice> findByTypeAndOrderIdAndStatusNotForUpdate(@Param("type") InvoiceType type,
            @Param("orderId") Long orderId, @Param("excluded") InvoiceStatus excluded);

    /** The list query. A filter that is null is not applied. */
    @Query("select i from Invoice i where (:status is null or i.status = :status)"
            + " and (:type is null or i.type = :type)"
            + " and (:partyId is null or i.partyId = :partyId)")
    Page<Invoice> search(@Param("status") InvoiceStatus status, @Param("type") InvoiceType type,
            @Param("partyId") String partyId, Pageable pageable);

    /** Invoices in one of the given statuses that were due before today and still have a balance (rows locked). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from Invoice i where i.status in :statuses and i.dueDate < :today and i.balanceDue > 0")
    List<Invoice> findPastDueForUpdate(@Param("statuses") Collection<InvoiceStatus> statuses,
            @Param("today") LocalDate today);

    /** The summed amounts per invoice type, leaving out invoices in status {@code excluded}. */
    @Query("select i.type as type, sum(i.totalAmount) as totalInvoiced, sum(i.amountPaid) as totalPaid,"
            + " sum(i.balanceDue) as totalOutstanding from Invoice i where i.status <> :excluded group by i.type")
    List<InvoiceTotals> totalsByTypeExcluding(@Param("excluded") InvoiceStatus excluded);

    /** How many invoices each status has. A status without invoices has no row. */
    @Query("select i.status as status, count(i) as total from Invoice i group by i.status")
    List<StatusCount> countByStatus();

    /**
     * Fills open_key on open invoices that were stored before the column existed (see Invoice#openKey), oldest
     * first. UPDATE IGNORE skips a row whose key another open invoice already has; such a row keeps NULL until
     * finance cancels the extra invoice. Running it again changes nothing. The two infixes are parameters so
     * that the key looks exactly like the one Invoice#openKey builds.
     */
    @Modifying
    @Transactional
    @Query(nativeQuery = true, value = "UPDATE IGNORE invoices SET open_key = CASE WHEN order_id IS NOT NULL"
            + " THEN CONCAT(type, :orderInfix, order_id) ELSE CONCAT(type, :poInfix, purchase_order_id) END"
            + " WHERE open_key IS NULL AND status <> :cancelled"
            + " AND (order_id IS NOT NULL OR purchase_order_id IS NOT NULL) ORDER BY id")
    int backfillOpenKeys(@Param("orderInfix") String orderInfix, @Param("poInfix") String poInfix,
            @Param("cancelled") String cancelled);
}
