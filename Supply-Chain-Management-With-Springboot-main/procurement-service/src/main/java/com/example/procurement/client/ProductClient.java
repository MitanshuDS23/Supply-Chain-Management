package com.example.procurement.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/**
 * Reads products and suppliers from product-service. Inside a user request the caller's own token is sent
 * along (every logged-in user may read the catalog); in the Kafka listener, where there is no caller, a
 * SERVICE token is created automatically.
 */
@FeignClient(name = "product-service", url = "${clients.product-service.url:}")
public interface ProductClient {

    @GetMapping("/products/{id}")
    ProductDto getProduct(@PathVariable("id") Long id);

    @GetMapping("/suppliers/{id}")
    SupplierDto getSupplier(@PathVariable("id") String id);
}
