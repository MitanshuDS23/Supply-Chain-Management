package com.example.springapp.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ResourceNotFoundException;
import com.example.common.web.ServiceUnavailableException;
import com.example.springapp.client.InventoryClient;
import com.example.springapp.dto.InventoryDTO;
import com.example.springapp.dto.ProductDTO;
import com.example.springapp.dto.RecommendationSummary;
import com.example.springapp.dto.TopProduct;
import com.example.springapp.models.StockRecommendation;
import com.example.springapp.models.UrgencyLevel;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.example.springapp.service.RecommendationCalculator.orZero;

/**
 * Works out which products should be restocked. Nothing is stored: every request reads the stock from
 * inventory-service and adds the 30-day sales rate (inventory-service) and the supplier (product-service)
 * when those are available.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class RecommendationService {

    static final int INVENTORY_PAGE_SIZE = 500;
    static final int MAX_INVENTORY_PAGES = 200;
    static final int MAX_TOP_PRODUCTS = 100;

    /** Most urgent first, then soonest stockout, then lowest stock. */
    static final Comparator<StockRecommendation> BY_URGENCY = Comparator
            .comparing(StockRecommendation::getUrgencyLevel)
            .thenComparing(StockRecommendation::getDaysUntilStockout)
            .thenComparing(StockRecommendation::getCurrentStock)
            .thenComparing(StockRecommendation::getProductId, Comparator.nullsLast(Comparator.naturalOrder()));

    private final InventoryClient inventoryClient;
    private final CatalogLookups lookups;
    private final TopProductsTracker topProducts;

    /** Every item whose stock is at or below its reorder level. */
    public List<StockRecommendation> getStockRecommendations() {
        List<InventoryDTO> lowStockItems = new ArrayList<>();
        for (InventoryDTO item : fetchAllInventory()) {
            if (RecommendationCalculator.needsRestock(orZero(item.getCurrentStock()), orZero(item.getReorderLevel()))) {
                lowStockItems.add(item);
            }
        }
        return toRecommendations(lowStockItems);
    }

    /** CRITICAL and HIGH recommendations only. */
    public List<StockRecommendation> getAlerts() {
        List<StockRecommendation> alerts = new ArrayList<>();
        for (StockRecommendation recommendation : getStockRecommendations()) {
            UrgencyLevel urgency = recommendation.getUrgencyLevel();
            if (urgency == UrgencyLevel.CRITICAL || urgency == UrgencyLevel.HIGH) {
                alerts.add(recommendation);
            }
        }
        return List.copyOf(alerts);
    }

    /** Items whose stock is at or below {@code percent}% (0..100) of their reorder level. */
    public List<StockRecommendation> getByThreshold(double percent) {
        boolean validPercent = percent >= 0 && percent <= 100;
        if (!validPercent) {
            throw new BadRequestException("percent must be between 0 and 100");
        }
        List<InventoryDTO> matchingItems = new ArrayList<>();
        for (InventoryDTO item : fetchAllInventory()) {
            if (RecommendationCalculator.withinThreshold(orZero(item.getCurrentStock()),
                    orZero(item.getReorderLevel()), percent)) {
                matchingItems.add(item);
            }
        }
        return toRecommendations(matchingItems);
    }

    /** 404 when the product has no inventory record or does not need restocking. */
    public StockRecommendation getRecommendationForProduct(Long productId) {
        InventoryDTO inventory;
        try {
            inventory = inventoryClient.getInventoryByProductId(productId);
        } catch (FeignException e) {
            if (e.status() == 404) {
                throw new ResourceNotFoundException("No inventory record for product " + productId);
            }
            throw inventoryUnavailable(e);
        }
        if (inventory == null) {
            throw new ResourceNotFoundException("No inventory record for product " + productId);
        }
        int stock = orZero(inventory.getCurrentStock());
        int reorderLevel = orZero(inventory.getReorderLevel());
        if (!RecommendationCalculator.needsRestock(stock, reorderLevel)) {
            throw new ResourceNotFoundException("No recommendation needed for product " + productId
                    + ": stock " + stock + " is above the reorder level " + reorderLevel);
        }
        Double salesRate = lookups.salesRates(List.of(productId)).get(productId);
        return toRecommendation(inventory, salesRate);
    }

    /** How many recommendations there are in total and per urgency level. */
    public RecommendationSummary getSummary() {
        List<StockRecommendation> all = getStockRecommendations();
        return new RecommendationSummary(all.size(), count(all, UrgencyLevel.CRITICAL),
                count(all, UrgencyLevel.HIGH), count(all, UrgencyLevel.MEDIUM));
    }

    public List<TopProduct> getTopProducts(int limit) {
        if (limit < 1 || limit > MAX_TOP_PRODUCTS) {
            throw new BadRequestException("limit must be between 1 and " + MAX_TOP_PRODUCTS);
        }
        return topProducts.top(limit);
    }

    // ------------------------------------------------------------------ helpers

    /**
     * Turns the stock records into recommendations, most urgent first. The sales rates of all items are
     * fetched together (one call per 500 items), not one call per item.
     */
    private List<StockRecommendation> toRecommendations(List<InventoryDTO> items) {
        List<Long> productIds = new ArrayList<>();
        for (InventoryDTO item : items) {
            productIds.add(item.getProductId());
        }
        Map<Long, Double> salesRates = lookups.salesRates(productIds);

        List<StockRecommendation> recommendations = new ArrayList<>();
        for (InventoryDTO item : items) {
            recommendations.add(toRecommendation(item, salesRates.get(item.getProductId())));
        }
        recommendations.sort(BY_URGENCY);
        return List.copyOf(recommendations);
    }

    /** @param salesRate the 30-day daily sales rate, or null when unknown (averageDailyConsumption is used then) */
    StockRecommendation toRecommendation(InventoryDTO inventory, Double salesRate) {
        int stock = orZero(inventory.getCurrentStock());
        int reorderLevel = orZero(inventory.getReorderLevel());
        int maxCapacity = orZero(inventory.getMaxCapacity());

        double dailyRate = RecommendationCalculator.effectiveDailyRate(salesRate,
                inventory.getAverageDailyConsumption());
        int daysUntilStockout = RecommendationCalculator.daysUntilStockout(stock, dailyRate);

        // The product is only needed for the supplier (and the name, if inventory has none). It may be missing.
        ProductDTO product = lookups.product(inventory.getProductId()).orElse(null);
        String productName = inventory.getProductName();
        if (productName == null && product != null) {
            productName = product.getName();
        }

        return StockRecommendation.builder()
                .productId(inventory.getProductId())
                .productName(productName)
                .currentStock(stock)
                .reorderLevel(reorderLevel)
                .maxCapacity(maxCapacity)
                .recommendedQuantity(RecommendationCalculator.recommendedQuantity(maxCapacity, stock))
                .urgencyLevel(RecommendationCalculator.urgency(stock, reorderLevel, daysUntilStockout))
                .supplierId(product == null ? null : product.getSupplierId())
                .supplierName(product == null ? null : product.getSupplierName())
                .daysUntilStockout(daysUntilStockout)
                .dailySalesRate(Math.round(dailyRate * 10_000.0) / 10_000.0)
                .build();
    }

    /**
     * Reads the whole inventory, page by page. It stops at an empty page or at a page that brings nothing new,
     * so it works whether or not inventory-service limits the page size. Each product is kept once.
     */
    List<InventoryDTO> fetchAllInventory() {
        Map<Long, InventoryDTO> byProductId = new LinkedHashMap<>();
        try {
            for (int page = 0; page < MAX_INVENTORY_PAGES; page++) {
                List<InventoryDTO> items = inventoryClient.getAllInventory(page, INVENTORY_PAGE_SIZE);
                if (items == null || items.isEmpty()) {
                    break;
                }
                int countBefore = byProductId.size();
                for (InventoryDTO item : items) {
                    if (item != null && item.getProductId() != null) {
                        byProductId.putIfAbsent(item.getProductId(), item);
                    }
                }
                boolean nothingNew = byProductId.size() == countBefore;
                if (nothingNew) {
                    break;
                }
            }
        } catch (FeignException e) {
            throw inventoryUnavailable(e);
        }
        return List.copyOf(byProductId.values());
    }

    private static ServiceUnavailableException inventoryUnavailable(FeignException e) {
        log.warn("inventory-service call failed ({}): {}", e.status(), e.getMessage());
        return new ServiceUnavailableException("Inventory data is unavailable (inventory-service returned "
                + (e.status() > 0 ? e.status() : "no response") + "); recommendations cannot be computed");
    }

    private static int count(List<StockRecommendation> recommendations, UrgencyLevel level) {
        int count = 0;
        for (StockRecommendation recommendation : recommendations) {
            if (recommendation.getUrgencyLevel() == level) {
                count++;
            }
        }
        return count;
    }
}
