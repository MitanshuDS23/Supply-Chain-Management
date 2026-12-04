package com.example.springapp.repositories;

import com.example.springapp.models.Product;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/** Database access for products. */
public interface ProductRepository extends JpaRepository<Product, Long> {

    Page<Product> findByCategoryIgnoreCase(String category, Pageable pageable);

    Page<Product> findBySupplierId(String supplierId, Pageable pageable);

    Page<Product> findByNameContainingIgnoreCase(String name, Pageable pageable);

    boolean existsByBarcode(String barcode);

    boolean existsByBarcodeAndIdNot(String barcode, Long id);

    long countBySupplierId(String supplierId);

    /**
     * Copies a supplier's new name into its products. Such an update query does not change the version by
     * itself, so it adds 1 to it: an edit of one of these products that started before the rename then gets a 409.
     */
    @Modifying
    @Query("update Product p set p.supplierName = :name, p.version = p.version + 1 where p.supplierId = :supplierId")
    int updateSupplierName(@Param("supplierId") String supplierId, @Param("name") String name);
}
