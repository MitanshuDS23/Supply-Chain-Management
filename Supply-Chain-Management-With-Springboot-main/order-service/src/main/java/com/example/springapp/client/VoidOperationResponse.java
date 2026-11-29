package com.example.springapp.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * The part of the void response the order-service logs. {@code applied} is true when the original
 * operation had been applied and was undone, false when there was nothing to undo (it never arrived, or
 * it was voided before).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record VoidOperationResponse(String operationId, String status, Boolean applied) {
}
