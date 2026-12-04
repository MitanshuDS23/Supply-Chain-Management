package com.example.springapp.controllers;

import com.example.common.security.Authz;
import com.example.springapp.dto.MessageResponse;
import com.example.springapp.dto.ProductCreateRequest;
import com.example.springapp.dto.ProductResponse;
import com.example.springapp.dto.ProductUpdateRequest;
import com.example.springapp.models.Product;
import com.example.springapp.service.ProductService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** REST endpoints for products (reached through the gateway as /api/products). */
@RestController
@RequestMapping("/products")
@RequiredArgsConstructor
public class ProductController {

    private final ProductService productService;

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    @PreAuthorize(Authz.CATALOG_WRITE)
    public ProductResponse addProduct(@Valid @RequestBody ProductCreateRequest request) {
        Product product = productService.createProduct(request);
        return new ProductResponse("Product added successfully with ID: " + product.getId(), product);
    }

    /** Returns a Page (products in "content" plus the totals); the other lists return a plain JSON array. */
    @GetMapping
    @PreAuthorize(Authz.AUTHENTICATED)
    public Page<Product> getAllProducts(@RequestParam(defaultValue = "0") int pageNo,
            @RequestParam(defaultValue = "10") int pageSize) {
        return productService.getAllProducts(pageNo, pageSize);
    }

    @GetMapping("/{id}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public Product getProductById(@PathVariable Long id) {
        return productService.getProductById(id);
    }

    /** Updates only the fields that are sent. 400 if the body has quantity (stock is changed in /inventory). */
    @PutMapping("/{id}")
    @PreAuthorize(Authz.CATALOG_WRITE)
    public ProductResponse updateProduct(@PathVariable Long id, @Valid @RequestBody ProductUpdateRequest request) {
        return new ProductResponse("Product updated successfully", productService.updateProduct(id, request));
    }

    /** 409 while an open purchase order contains the product; 503 if procurement-service cannot be asked. */
    @DeleteMapping("/{id}")
    @PreAuthorize(Authz.CATALOG_WRITE)
    public MessageResponse deleteProduct(@PathVariable Long id) {
        productService.deleteProduct(id);
        return new MessageResponse("Product deleted successfully");
    }

    @GetMapping("/category/{category}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Product> getProductsByCategory(@PathVariable String category,
            @RequestParam(defaultValue = "0") int pageNo, @RequestParam(defaultValue = "100") int pageSize) {
        return productService.getProductsByCategory(category, pageNo, pageSize);
    }

    @GetMapping("/supplier/{supplierId}")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Product> getProductsBySupplier(@PathVariable String supplierId,
            @RequestParam(defaultValue = "0") int pageNo, @RequestParam(defaultValue = "100") int pageSize) {
        return productService.getProductsBySupplier(supplierId, pageNo, pageSize);
    }

    @GetMapping("/search")
    @PreAuthorize(Authz.AUTHENTICATED)
    public List<Product> searchProducts(@RequestParam String keyword,
            @RequestParam(defaultValue = "0") int pageNo, @RequestParam(defaultValue = "100") int pageSize) {
        return productService.searchProducts(keyword, pageNo, pageSize);
    }
}
