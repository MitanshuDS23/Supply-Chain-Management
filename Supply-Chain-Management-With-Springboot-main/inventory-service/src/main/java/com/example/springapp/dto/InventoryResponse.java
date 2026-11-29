package com.example.springapp.dto;

import com.example.springapp.models.Inventory;

/** {@code {message, inventory}} body of inventory write operations. */
public record InventoryResponse(String message, Inventory inventory) {
}
