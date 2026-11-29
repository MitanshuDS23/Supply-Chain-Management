package com.example.procurement.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** Body of PUT /purchase-orders/{id}/receive: the goods that arrived for the purchase order. */
public record ReceiveRequest(
        @NotEmpty(message = "at least one item is required") @Size(max = 200)
        List<@Valid @NotNull ReceiveItemRequest> items) {
}
