package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import com.example.springapp.dto.ProductSummary;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Reads a product from product-service. Used when a stock record is created (does the product exist, what is its
 * name and starting stock) and to check every product-events record before inventory acts on it.
 *
 * <p>The call is made with inventory-service's own SERVICE token, not with the caller's token. The caller was
 * already checked here (or there is no caller at all, in a Kafka listener), and a SERVICE token that another
 * service sent to inventory-service is not valid for product-service.
 */
@FeignClient(name = "product-service", configuration = ServiceAuthFeignConfiguration.class)
public interface ProductClient {

    @GetMapping("/products/{id}")
    ProductSummary getProductById(@PathVariable("id") Long id);
}
