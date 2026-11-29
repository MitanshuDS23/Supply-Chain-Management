package com.example.warehouse.client;

import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** Catalog read; the caller's JWT is forwarded (any authenticated user may read products). */
@FeignClient(name = "product-service", url = "${clients.product-service.url:}")
public interface ProductClient {

    @GetMapping("/products/{id}")
    ProductDto getProduct(@PathVariable("id") Long id);
}
