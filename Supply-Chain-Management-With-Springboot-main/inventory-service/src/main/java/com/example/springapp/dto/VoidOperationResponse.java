package com.example.springapp.dto;

import com.example.springapp.models.Inventory;
import com.example.springapp.models.StockOperation;
import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Body of POST /inventory/operations/void: {@code {operationId, status:"VOIDED", applied, inventory}}.
 * {@code applied} is true when an applied operation was reversed now (then {@code inventory} is the stock record
 * after the reversal); false when there was nothing to reverse (never applied, or voided before), in which case
 * {@code inventory} is omitted.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record VoidOperationResponse(String operationId, StockOperation.Status status, boolean applied,
        Inventory inventory) {

    public static VoidOperationResponse reversed(String operationId, Inventory inventory) {
        return new VoidOperationResponse(operationId, StockOperation.Status.VOIDED, true, inventory);
    }

    public static VoidOperationResponse nothingToReverse(String operationId) {
        return new VoidOperationResponse(operationId, StockOperation.Status.VOIDED, false, null);
    }
}
