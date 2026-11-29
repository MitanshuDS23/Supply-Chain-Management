package com.example.shipment.repository;

import com.example.shipment.domain.Shipment;
import com.example.shipment.domain.ShipmentStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Database access for shipments. */
public interface ShipmentRepository extends JpaRepository<Shipment, Long> {

    /**
     * Loads the shipment and locks its row until the transaction ends. Every change of a shipment starts with
     * such a lock, so two changes of the same shipment (for example a REST call and a Kafka event) run one
     * after the other.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Shipment s where s.id = :id")
    Optional<Shipment> findByIdForUpdate(@Param("id") Long id);

    /** The order's active (not cancelled) shipment, with its row locked as in {@link #findByIdForUpdate}. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Shipment s where s.activeOrderId = :orderId")
    Optional<Shipment> findActiveByOrderIdForUpdate(@Param("orderId") Long orderId);

    /** True when the order has a shipment that is not cancelled. */
    boolean existsByActiveOrderId(Long orderId);

    /** True when the order has a shipment in any status. */
    boolean existsByOrderId(Long orderId);

    boolean existsByTrackingNumber(String trackingNumber);

    Optional<Shipment> findByTrackingNumber(String trackingNumber);

    Optional<Shipment> findByActiveOrderId(Long orderId);

    /** The order's newest shipment, whatever its status. */
    Optional<Shipment> findFirstByOrderIdOrderByCreatedAtDescIdDesc(Long orderId);

    /** A customer's own shipments ("my shipments"); with a status, only the shipments in that status. */
    @Query("select s from Shipment s where s.customerId = :customerId and (:status is null or s.status = :status)")
    Page<Shipment> findOwn(@Param("customerId") String customerId, @Param("status") ShipmentStatus status,
            Pageable pageable);

    /** All shipments; status and delivery agent are optional filters (null means "any"). */
    @Query("select s from Shipment s where (:status is null or s.status = :status)"
            + " and (:agent is null or s.deliveryAgentId = :agent)")
    Page<Shipment> search(@Param("status") ShipmentStatus status, @Param("agent") String deliveryAgentId,
            Pageable pageable);
}
