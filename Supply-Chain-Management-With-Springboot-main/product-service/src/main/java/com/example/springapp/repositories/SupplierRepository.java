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

public interface SupplierRepository extends JpaRepository<Supplier, String> {

    Page<Supplier> findByRatingGreaterThanEqual(Double rating, Pageable pageable);

    /**
     * Shared row lock (SELECT ... FOR SHARE) taken while a product is linked to the supplier, so a
     * concurrent supplier deletion cannot leave the product with a dangling supplierId.
     */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select s from Supplier s where s.id = :id")
    Optional<Supplier> findByIdForShare(@Param("id") String id);

    /** Exclusive row lock taken before deleting, see {@link #findByIdForShare}. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Supplier s where s.id = :id")
    Optional<Supplier> findByIdForUpdate(@Param("id") String id);
}
