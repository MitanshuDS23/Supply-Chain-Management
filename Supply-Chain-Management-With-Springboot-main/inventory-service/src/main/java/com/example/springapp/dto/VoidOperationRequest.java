package com.example.springapp.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/** POST /inventory/operations/void: the operation to compensate and the product it was (or would be) applied to. */
public record VoidOperationRequest(
        @NotBlank @Size(max = 100)
        @Pattern(regexp = StockChangeRequest.OPERATION_ID_PATTERN, message = StockChangeRequest.OPERATION_ID_MESSAGE)
        String operationId,
        @NotNull @Positive Long productId) {
}
