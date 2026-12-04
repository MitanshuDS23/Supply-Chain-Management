package com.example.springapp.dto;

import com.example.springapp.models.Product;

/** Answer of POST /products and PUT /products/{id}: a message and the saved product. */
public record ProductResponse(String message, Product product) {
}
