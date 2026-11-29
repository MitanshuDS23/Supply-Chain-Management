package com.example.warehouse.service;

import com.example.common.web.BadRequestException;
import com.example.common.web.ServiceUnavailableException;
import com.example.warehouse.client.ProductClient;
import com.example.warehouse.client.ProductDto;
import feign.FeignException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** Looks products up in product-service: an unknown product is a 400, product-service being down is a 503. */
@Service
@Slf4j
@RequiredArgsConstructor
public class CatalogService {

    private final ProductClient productClient;

    public String requireProductName(Long productId) {
        ProductDto product;
        try {
            product = productClient.getProduct(productId);
        } catch (FeignException.NotFound e) {
            product = null;
        } catch (RuntimeException e) {
            int status = e instanceof FeignException feignError ? feignError.status() : -1;
            log.warn("product-service lookup of product {} failed (status {}): {}", productId, status, e.getMessage());
            throw new ServiceUnavailableException("product-service is unavailable, could not verify product " + productId);
        }
        if (product == null) {
            throw new BadRequestException("Unknown product: " + productId);
        }
        return product.name();
    }
}
