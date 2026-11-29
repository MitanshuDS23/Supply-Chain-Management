package com.example.springapp.repositories;

import com.example.springapp.models.StockTransaction;
import com.example.springapp.models.TransactionType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** Database access for the stock ledger (table "stock_transactions"). */
public interface StockTransactionRepository extends JpaRepository<StockTransaction, Long> {

    Page<StockTransaction> findByProductId(Long productId, Pageable pageable);

    /**
     * Adds up the ledger quantities (with their sign) since the given time, per product and transaction type, in
     * one query for all the given products and types (it uses the index on product_id, transaction_date).
     * A product/type pair without rows is simply missing from the result.
     */
    @Query("select new com.example.springapp.repositories.QuantityTotal(t.productId, t.transactionType, sum(t.quantity)) "
            + "from StockTransaction t where t.productId in :productIds and t.transactionType in :types "
            + "and t.transactionDate >= :since group by t.productId, t.transactionType")
    List<QuantityTotal> sumQuantitiesByProductAndType(@Param("productIds") Collection<Long> productIds,
            @Param("types") Collection<TransactionType> types, @Param("since") LocalDateTime since);
}
