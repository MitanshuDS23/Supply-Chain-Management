package com.example.springapp.repositories;

import com.example.springapp.models.Supplier;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

/** Database access for suppliers. */
public interface SupplierRepository extends JpaRepository<Supplier, String> {

    Page<Supplier> findByRatingGreaterThanEqual(Double rating, Pageable pageable);

    /**
     * Locks the supplier row for reading (SELECT ... FOR SHARE) until the transaction ends, so the supplier
     * cannot be deleted while a product is linked to it.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select s from Supplier s where s.id = :id")
    Optional<Supplier> findByIdForShare(@Param("id") String id);

    /** Locks the row for writing (SELECT ... FOR UPDATE) before a delete; waits until no product is being linked. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Supplier s where s.id = :id")
    Optional<Supplier> findByIdForUpdate(@Param("id") String id);
}
