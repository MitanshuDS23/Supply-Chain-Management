package com.example.springapp.dto;

import com.example.springapp.models.Product;

/**
 * {@code {message, product}} body of product write operations.
 *
 * <p>In the product JSON (here and in GET /products), {@code quantity} is the <em>initial stock</em> given
 * when the product was created. It is not the live stock level: that is owned by inventory-service
 * ({@code GET /inventory/{productId}} -> {@code currentStock}) and can no longer be changed through
 * PUT /products. {@code version} is the product's optimistic-lock version (read-only).</p>
 */
public record ProductResponse(String message, Product product) {
}
