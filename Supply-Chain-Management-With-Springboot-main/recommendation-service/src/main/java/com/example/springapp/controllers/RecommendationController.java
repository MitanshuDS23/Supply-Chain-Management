package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.RecommendationSummary;
import com.example.springapp.dto.TopProduct;
import com.example.springapp.models.StockRecommendation;
import com.example.springapp.service.InventoryAlertBuffer;
import com.example.springapp.service.InventoryAlertBuffer.InventoryAlert;
import com.example.springapp.service.RecommendationService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** REST endpoints for restock recommendations. All of them are for internal staff (Authz.STAFF). */
@RestController
@RequestMapping("/recommendations")
@RequiredArgsConstructor
public class RecommendationController {

    private final RecommendationService recommendationService;
    private final InventoryAlertBuffer alertBuffer;

    @GetMapping
    @PreAuthorize(Authz.STAFF)
    public List<StockRecommendation> getAllRecommendations() {
        return recommendationService.getStockRecommendations();
    }

    @GetMapping("/alerts")
    @PreAuthorize(Authz.STAFF)
    public List<StockRecommendation> getAlerts() {
        return recommendationService.getAlerts();
    }

    @GetMapping("/threshold/{percent}")
    @PreAuthorize(Authz.STAFF)
    public List<StockRecommendation> getByThreshold(@PathVariable double percent) {
        return recommendationService.getByThreshold(percent);
    }

    @GetMapping("/summary")
    @PreAuthorize(Authz.STAFF)
    public RecommendationSummary getSummary() {
        return recommendationService.getSummary();
    }

    @GetMapping("/top-products")
    @PreAuthorize(Authz.STAFF)
    public List<TopProduct> getTopProducts(@RequestParam(defaultValue = "10") int limit) {
        return recommendationService.getTopProducts(limit);
    }

    /** The last 100 LOW_STOCK_ALERT / OUT_OF_STOCK events received from inventory-events, newest first. */
    @GetMapping("/events")
    @PreAuthorize(Authz.STAFF)
    public List<InventoryAlert> getRecentEvents() {
        return alertBuffer.recent();
    }

    @GetMapping("/{productId}")
    @PreAuthorize(Authz.STAFF)
    public StockRecommendation getRecommendationForProduct(@PathVariable Long productId) {
        return recommendationService.getRecommendationForProduct(productId);
    }
}
