package com.example.springapp.repositories;

import com.example.springapp.models.OrderStatus;
import com.example.springapp.models.Orders;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

/** Database access for orders. */
public interface OrdersRepo extends JpaRepository<Orders, Long> {

    Page<Orders> findByCustomerid(String customerid, Pageable pageable);

    List<Orders> findByCustomerid(String customerid, Sort sort);

    List<Orders> findByStatus(OrderStatus status, Sort sort);

    List<Orders> findByStatusAndCustomerid(OrderStatus status, String customerid, Sort sort);

    /**
     * Loads the order and locks its row until the transaction ends, so two changes of the same order (for
     * example accept and cancel, or a REST call and a Kafka event) run one after the other, never together.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select o from Orders o where o.id = :id")
    Optional<Orders> findByIdForUpdate(@Param("id") Long id);
}
