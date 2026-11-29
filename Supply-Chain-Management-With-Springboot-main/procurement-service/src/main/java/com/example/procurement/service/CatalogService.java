package com.example.procurement.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ServiceUnavailableException;
import com.example.procurement.client.ProductClient;
import com.example.procurement.client.ProductDto;
import com.example.procurement.client.SupplierDto;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Optional;

/**
 * Looks up suppliers and products in product-service and handles its errors in one place: a 404 means
 * "not known" (empty result, which the callers turn into a 400 "Unknown ..."), every other failure is a 503.
 * For suppliers a 400 also means "not known": product-service (or its firewall) rejects a supplier id that
 * it could never have stored, such as one with '%' or ';'.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class CatalogService {

    private final ProductClient productClient;

    /** Returns the supplier, or throws a 400 "Unknown supplier" if product-service does not know it. */
    public SupplierDto requireSupplier(String supplierId) {
        return findSupplier(supplierId)
                .orElseThrow(() -> new BadRequestException("Unknown supplier: " + supplierId));
    }

    /** Returns the product, or throws a 400 "Unknown product" if product-service does not know it. */
    public ProductDto requireProduct(Long productId) {
        return findProduct(productId)
                .orElseThrow(() -> new BadRequestException("Unknown product: " + productId));
    }

    /** The supplier, or empty if product-service does not know it. A 503 if product-service cannot be asked. */
    public Optional<SupplierDto> findSupplier(String supplierId) {
        try {
            return Optional.ofNullable(productClient.getSupplier(supplierId));
        } catch (FeignException.NotFound e) {
            return Optional.empty();
        } catch (FeignException.BadRequest e) {
            log.info("product-service rejected supplier id '{}' as malformed (400): {}", supplierId,
                    DownstreamErrors.message(e));
            return Optional.empty();
        } catch (RuntimeException e) {
            throw unavailable("supplier " + supplierId, e);
        }
    }

    /** The product, or empty if product-service does not know it. A 503 if product-service cannot be asked. */
    public Optional<ProductDto> findProduct(Long productId) {
        try {
            return Optional.ofNullable(productClient.getProduct(productId));
        } catch (FeignException.NotFound e) {
            return Optional.empty();
        } catch (RuntimeException e) {
            throw unavailable("product " + productId, e);
        }
    }

    /** Logs the failed lookup and builds the 503 error for it. */
    private ServiceUnavailableException unavailable(String what, RuntimeException e) {
        log.warn("product-service lookup of {} failed (status {}): {}", what, DownstreamErrors.status(e),
                DownstreamErrors.message(e));
        return new ServiceUnavailableException("product-service is unavailable, could not verify " + what
                + " (" + DownstreamErrors.message(e) + ")");
    }
}
