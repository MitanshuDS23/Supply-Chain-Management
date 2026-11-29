package com.example.springapp.repositories;

import com.example.springapp.models.StockOperation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

/**
 * Database access for the stored operationIds (table "stock_operations"). The service reads them only after it
 * has locked the product's stock row, so a plain read (no lock of its own) always sees what the previous change
 * of that product left behind.
 */
public interface StockOperationRepository extends JpaRepository<StockOperation, Long> {

    Optional<StockOperation> findByOperationId(String operationId);
}
