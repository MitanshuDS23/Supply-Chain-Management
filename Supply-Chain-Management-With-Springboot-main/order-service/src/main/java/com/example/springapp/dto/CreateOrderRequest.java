package com.example.springapp.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

/** POST /orders body: {items*:[{productId, quantity>0}], shippingAddress, notes, customerid?}. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CreateOrderRequest {

    @NotEmpty(message = "at least one item is required")
    @Size(max = 100, message = "an order can contain at most 100 items")
    private List<@NotNull(message = "item must not be null") @Valid OrderItemRequest> items;

    @Size(max = 500, message = "shippingAddress must be at most 500 characters")
    private String shippingAddress;

    @Size(max = 500, message = "notes must be at most 500 characters")
    private String notes;

    /** Only honoured for staff (ADMIN/MANAGER/SERVICE); a CUSTOMER always orders for themselves. */
    @Size(max = 100, message = "customerid must be at most 100 characters")
    private String customerid;
}
