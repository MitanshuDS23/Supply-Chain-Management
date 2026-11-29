package com.example.springapp.service;

import com.example.springapp.client.InventoryClient;
import com.example.springapp.client.ProductClient;
import com.example.springapp.dto.ProductDTO;
import com.example.springapp.dto.SalesRateDTO;
import com.example.springapp.dto.SalesRatesRequest;
import feign.FeignException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Extra data for recommendations: the product (for its supplier) and the 30-day sales rates.
 * This data is optional, so a problem here never fails a recommendation:
 * <ul>
 * <li>on an error the lookup simply returns nothing;</li>
 * <li>when the other service looks down (product lookup: no connection or a 5xx answer; sales rates: any
 * failed call) it is not called again for {@link #BACKOFF_MS}, so it does not make every request slow;</li>
 * <li>results are kept in memory for a short time ({@link #PRODUCT_TTL_MS}, {@link #SALES_RATE_TTL_MS}).</li>
 * </ul>
 */
@Component
@Slf4j
public class CatalogLookups {

    static final long BACKOFF_MS = 30_000;
    static final long PRODUCT_TTL_MS = 5 * 60_000;
    static final long SALES_RATE_TTL_MS = 60_000;
    private static final int MAX_CACHED_PRODUCTS = 10_000;
    private static final int MAX_CACHED_SALES_RATES = 10_000;
    static final int SALES_RATE_DAYS = 30;
    /** inventory-service accepts at most 500 product ids per POST /inventory/sales-rates. */
    static final int MAX_IDS_PER_SALES_RATE_CALL = 500;

    private final ProductClient productClient;
    private final InventoryClient inventoryClient;
    /** Gives the current time in milliseconds (tests pass their own clock). */
    private final LongSupplier clock;

    private final Map<Long, CachedProduct> products = new ConcurrentHashMap<>();
    private final Map<Long, CachedRate> salesRates = new ConcurrentHashMap<>();
    /** Until this time product-service / the sales-rate endpoint is not called again (0 = no pause). */
    private volatile long productServiceRetryAt;
    private volatile long salesRateRetryAt;

    private record CachedProduct(Optional<ProductDTO> product, long loadedAt) {
    }

    /** {@code dailySalesRate} is null when inventory-service had no rate for the product. */
    private record CachedRate(Double dailySalesRate, long loadedAt) {
    }

    @Autowired
    public CatalogLookups(ProductClient productClient, InventoryClient inventoryClient) {
        this(productClient, inventoryClient, System::currentTimeMillis);
    }

    CatalogLookups(ProductClient productClient, InventoryClient inventoryClient, LongSupplier clock) {
        this.productClient = productClient;
        this.inventoryClient = inventoryClient;
        this.clock = clock;
    }

    /**
     * The product (used for the supplier id and name). Kept in memory for a few minutes; while product-service
     * is down the old value is returned.
     */
    public Optional<ProductDTO> product(Long productId) {
        if (productId == null) {
            return Optional.empty();
        }
        long now = clock.getAsLong();
        CachedProduct cached = products.get(productId);
        boolean cacheIsFresh = cached != null && now - cached.loadedAt() < PRODUCT_TTL_MS;
        if (cacheIsFresh) {
            return cached.product();
        }
        boolean pausedAfterFailure = now < productServiceRetryAt;
        if (pausedAfterFailure) {
            return oldValueOrEmpty(cached);
        }
        try {
            Optional<ProductDTO> product = Optional.ofNullable(productClient.getProductById(productId));
            cache(productId, product, now);
            return product;
        } catch (FeignException e) {
            boolean productNotAvailable = e.status() >= 400 && e.status() < 500;
            if (productNotAvailable) {
                log.debug("Product {} not available from product-service ({})", productId, e.status());
                cache(productId, Optional.empty(), now);
                return Optional.empty();
            }
            backOffProducts(now, e);
        } catch (RuntimeException e) {
            backOffProducts(now, e);
        }
        return oldValueOrEmpty(cached);
    }

    private static Optional<ProductDTO> oldValueOrEmpty(CachedProduct cached) {
        return cached != null ? cached.product() : Optional.empty();
    }

    /**
     * The 30-day daily sales rates of the given products, by product id. A product with an unknown rate is
     * left out (the caller then uses averageDailyConsumption). Rates fetched less than
     * {@link #SALES_RATE_TTL_MS} ago come from memory; the others are fetched from inventory-service, at most
     * {@link #MAX_IDS_PER_SALES_RATE_CALL} ids per call. When a call fails, its rates stay unknown and no call
     * is made for {@link #BACKOFF_MS}.
     */
    public Map<Long, Double> salesRates(Collection<Long> productIds) {
        long now = clock.getAsLong();
        Map<Long, Double> known = new HashMap<>();
        List<Long> toFetch = new ArrayList<>();
        for (Long productId : new LinkedHashSet<>(productIds)) {
            if (productId == null) {
                continue;
            }
            CachedRate cached = salesRates.get(productId);
            boolean cacheIsFresh = cached != null && now - cached.loadedAt() < SALES_RATE_TTL_MS;
            if (!cacheIsFresh) {
                toFetch.add(productId);
            } else if (cached.dailySalesRate() != null) {
                known.put(productId, cached.dailySalesRate());
            }
        }
        for (int from = 0; from < toFetch.size(); from += MAX_IDS_PER_SALES_RATE_CALL) {
            boolean pausedAfterFailure = now < salesRateRetryAt;
            if (pausedAfterFailure) {
                break;
            }
            int to = Math.min(toFetch.size(), from + MAX_IDS_PER_SALES_RATE_CALL);
            Optional<Map<Long, Double>> fetched = fetchSalesRates(toFetch.subList(from, to), now);
            if (fetched.isPresent()) {
                known.putAll(fetched.get());
            }
        }
        return known;
    }

    /** One call for a batch of ids. Remembers every requested id (rate known or not). Empty if the call failed. */
    private Optional<Map<Long, Double>> fetchSalesRates(List<Long> productIds, long now) {
        List<SalesRateDTO> response;
        try {
            response = inventoryClient.getSalesRates(new SalesRatesRequest(List.copyOf(productIds), SALES_RATE_DAYS));
        } catch (RuntimeException e) {
            backOffSalesRate(now, e);
            return Optional.empty();
        }
        Set<Long> requested = new HashSet<>(productIds);
        Map<Long, Double> fetched = new HashMap<>();
        if (response != null) {
            for (SalesRateDTO rate : response) {
                if (rate != null && rate.dailySalesRate() != null && requested.contains(rate.productId())) {
                    fetched.put(rate.productId(), rate.dailySalesRate());
                }
            }
        }
        if (salesRates.size() >= MAX_CACHED_SALES_RATES) {
            salesRates.clear();
        }
        for (Long productId : productIds) {
            salesRates.put(productId, new CachedRate(fetched.get(productId), now));
        }
        return Optional.of(fetched);
    }

    private void cache(Long productId, Optional<ProductDTO> product, long now) {
        if (products.size() >= MAX_CACHED_PRODUCTS) {
            products.clear();
        }
        products.put(productId, new CachedProduct(product, now));
    }

    private void backOffProducts(long now, RuntimeException e) {
        productServiceRetryAt = now + BACKOFF_MS;
        log.warn("product-service unavailable ({}); serving recommendations without fresh supplier data for {}s",
                e.getMessage(), BACKOFF_MS / 1000);
    }

    private void backOffSalesRate(long now, RuntimeException e) {
        salesRateRetryAt = now + BACKOFF_MS;
        log.warn("Sales-rate lookup unavailable ({}); using averageDailyConsumption for {}s",
                e.getMessage(), BACKOFF_MS / 1000);
    }
}
