package com.example.springapp.dto;

/** GET /recommendations/top-products element. */
public record TopProduct(Long productId, String productName, long unitsOrdered) {
}
