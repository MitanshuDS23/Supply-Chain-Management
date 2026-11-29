package com.example.springapp.client;

import com.example.common.security.ServiceAuthFeignConfiguration;
import com.example.springapp.dto.ProductDTO;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;

/** Supplier lookup for recommendations (optional enrichment; see CatalogLookups). */
@FeignClient(name = "product-service", contextId = "recommendationProductClient",
        configuration = ServiceAuthFeignConfiguration.class)
public interface ProductClient {

    @GetMapping("/products/{id}")
    ProductDTO getProductById(@PathVariable("id") Long id);
}
