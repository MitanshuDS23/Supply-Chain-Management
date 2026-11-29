package com.example.springapp.service;

import com.example.common.web.Paging;
import com.example.common.web.ResourceNotFoundException;
import com.example.springapp.dto.SalesRateResponse;
import com.example.springapp.models.StockTransaction;
import com.example.springapp.models.TransactionType;
import com.example.springapp.repositories.InventoryRepository;
import com.example.springapp.repositories.QuantityTotal;
import com.example.springapp.repositories.StockTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Reads the stock ledger: the transaction history of a product and its sales rate. */
@Service
@RequiredArgsConstructor
public class StockTransactionService {

    /** The only ledger types that count towards the sales rate. */
    private static final List<TransactionType> SALES_RATE_TYPES = List.of(TransactionType.SALE, TransactionType.RETURNED);

    private final StockTransactionRepository transactionRepository;
    private final InventoryRepository inventoryRepository;

    /** Newest first. 400 for an invalid page/size, 404 for a product without an inventory record. */
    @Transactional(readOnly = true)
    public Page<StockTransaction> getTransactions(Long productId, int page, int size) {
        Pageable pageable = Paging.of(page, size, Sort.by(Sort.Direction.DESC, "transactionDate", "id"));
        requireInventory(productId);
        return transactionRepository.findByProductId(productId, pageable);
    }

    /** Units sold per day over the last {@code days} days (sold minus returned, never negative). */
    @Transactional(readOnly = true)
    public SalesRateResponse getSalesRate(Long productId, int days) {
        requireInventory(productId);
        return getSalesRates(List.of(productId), days).get(0);
    }

    /**
     * POST /inventory/sales-rates: the same answer as {@link #getSalesRate}, for many products with one database
     * query. One entry per requested id (each id once), in the order of the request. Unlike the single endpoint,
     * an id without an inventory record is not an error: its rate comes from the ledger alone (0 if it has no
     * sales).
     */
    @Transactional(readOnly = true)
    public List<SalesRateResponse> getSalesRates(Collection<Long> productIds, int days) {
        List<Long> ids = distinctIds(productIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        LocalDateTime since = LocalDateTime.now().minusDays(days);
        // Totals per product. Ledger quantities have a sign: SALE rows are negative, RETURNED rows are positive.
        Map<Long, Long> sales = new HashMap<>();
        Map<Long, Long> returns = new HashMap<>();
        for (QuantityTotal total : transactionRepository.sumQuantitiesByProductAndType(ids, SALES_RATE_TYPES, since)) {
            long quantity = total.quantity() == null ? 0 : total.quantity();
            Long productId = total.productId();
            if (total.transactionType() == TransactionType.SALE) {
                sales.put(productId, sales.getOrDefault(productId, 0L) + quantity);
            } else if (total.transactionType() == TransactionType.RETURNED) {
                returns.put(productId, returns.getOrDefault(productId, 0L) + quantity);
            }
        }
        return ids.stream()
                .map(id -> salesRate(id, days, -sales.getOrDefault(id, 0L), returns.getOrDefault(id, 0L)))
                .toList();
    }

    /** The ids without nulls and duplicates, in their original order. */
    private static List<Long> distinctIds(Collection<Long> productIds) {
        List<Long> ids = new ArrayList<>();
        for (Long id : productIds) {
            if (id != null && !ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    /** totalSold = sold - returned (at least 0); dailySalesRate = totalSold / days, rounded to 4 decimals. */
    static SalesRateResponse salesRate(Long productId, int days, long sold, long returned) {
        long totalSold = Math.max(0, sold - returned);
        double dailyRate = BigDecimal.valueOf(totalSold)
                .divide(BigDecimal.valueOf(days), 4, RoundingMode.HALF_UP)
                .doubleValue();
        return new SalesRateResponse(productId, days, totalSold, dailyRate);
    }

    private void requireInventory(Long productId) {
        if (!inventoryRepository.existsByProductId(productId)) {
            throw new ResourceNotFoundException("Inventory not found for product: " + productId);
        }
    }
}
